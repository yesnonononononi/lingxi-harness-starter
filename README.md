# LingXi Harness Agent

An extensible execution framework for building Java AI agents. It provides model invocation, the agentic loop, tool execution, context management, MCP, Skills, workspace, runtime events, and execution control interfaces. Applications supply model configuration, tool permissions, approval rules, and persistence through requests.

## Table of Contents

- [Quick Start](#quick-start)
- [Workspace](#workspace)
- [Tool Registration and Permissions](#tool-registration-and-permissions)
- [Tool Concurrency Policy and Execution Behavior](#tool-concurrency-policy-and-execution-behavior)
- [Human Interaction and Approval Resume](#human-interaction-and-approval-resume)
- [Intercepting the Loop Lifecycle](#intercepting-the-loop-lifecycle)
- [Runtime Events and Persistence](#runtime-events-and-persistence)
- [MCP and Skills](#mcp-and-skills)
- [Context Compaction](#context-compaction)

## Quick Start

Requires Java 21. Add the starter to a Spring Boot application:

```xml
<dependency>
    <groupId>io.github.yesnonononononi</groupId>
    <artifactId>lingxi-harness-spring-boot-starter</artifactId>
    <version>1.1.7</version>
</dependency>
```

Select the model of a request through a `SensitiveDataProvider<ModelConfig>`:

The framework supplies no model configuration of its own. Every request names the model it runs on with `modelConfigSpec`, a `SensitiveDataSpec` of id and version that an application-provided `SensitiveDataProvider<ModelConfig>` resolves. The resolved configuration states the wire format, the complete endpoint, the credentials and the model name:

```java
TextModelConfig model = TextModelConfig.builder()
        .protocol(ModelProtocol.OPENAI)
        .baseUrl("https://api.example.com/v1/chat/completions")
        .apiKey(apiKey)
        .modelName("your-model")
        .timeout(Duration.ofSeconds(60))
        .build();
```

`base-url` is the complete request endpoint and is sent verbatim by default: point it at the exact URL the provider serves (here `/v1/chat/completions`), not at the API root. `protocol` states the wire format, `openai` or `anthropic`, and is the only fact that selects an implementation. A request without a reference fails instead of borrowing a model from a properties file.

To state a base URL instead of every operation path, set `appendEndpoint(true)`: the gateway completes it from the protocol's own path table before routing (see [Endpoint completion](#endpoint-completion)).

Only loop policy remains as Spring properties:

```yaml
lingxi:
  agent:
    loop:
      max-consecutive-compactions: 3
      usage-report-interval: 5
```

The round budget is stated by each request instead: `AgentRequest.maxSteps` is how many model rounds
one execution may take (`AgentRequest.DEFAULT_MAX_STEPS`, 500, when unstated). `Execution.create`
copies it into the snapshot, so a run that resumes keeps the number its request declared; a
checkpoint written before the budget moved onto the request carries none and falls back to the
budget its request states. A loop that reaches the budget throws `MaxStepsExceededException`.

Inject `DefaultChatAgent` and submit the full context:

```java
import com.summit.core.agent.AgentRequest;
import com.summit.core.agent.ContextSpec;
import com.summit.core.agent.Execution;
import com.summit.core.conf.SensitiveDataSpec;
import com.summit.core.conversation.message.UserMessageEntity;
import com.summit.runtime.agent.DefaultChatAgent;
import java.util.List;

// agent is the Spring-injected DefaultChatAgent.
Execution execution = agent.execute(AgentRequest.builder()
        .maxSteps(20)
        .contextSpec(ContextSpec.builder()
                .context(List.of(UserMessageEntity.from("Introduce this project")))
                .systemPrompt("You are a project assistant. Answer based on facts.")
                .memory(List.of("Project conventions and user preferences"))
                .build())
        .modelConfigSpec(SensitiveDataSpec.builder().id(modelId).version(7).build())
        .build());
```

`execute` is a synchronous call. When it returns, the execution has completed, been suspended, or been cancelled; a failed execution throws an exception. For asynchronous HTTP/SSE services, the application schedules the execution thread and forwards events through `RuntimeListener`.

- History for each new request comes from `AgentRequest.contextSpec.context`; the framework does not query history automatically by conversation ID.
- Callers and persisted request JSON using the former top-level `messages` / `systemPrompt` fields must move them into `contextSpec.context` / `contextSpec.systemPrompt` before reuse.
- `contextSpec.systemPrompt` is provided by the application; the framework separately assembles workspace, MCP, and Skills information.
- `contextSpec.memory` supplies optional memory bodies rendered in the system prompt. Null and blank entries are omitted. In token audits, `otherTokens.memoryTokens` estimates the joined memory body (without the section heading or message framing); `attachmentTokens` estimates retained non-text user content. These are attribution details already covered by the corresponding system/user context estimates and must not be added to them. An unsupported attachment estimate reports `FAILED` without discarding the other audit fields.
- A request selects a stored model configuration with `modelConfigSpec`, a `SensitiveDataSpec` of id and version resolved through a `SensitiveDataProvider<ModelConfig>` bean. The reference is required: there is no framework-level configuration to fall back to, and nothing is merged field by field.
- `agent.createExecution(request)` creates a `CREATED` execution and saves it through the repository; `agent.execute(execution)` runs an existing object. Resuming preserves the original execution identity.

## Workspace

When `workspaceSpec` is not set, or is set to `null`, the local workspace is used by default, rooted at `System.getProperty("user.dir")`.

```java
import com.summit.core.workspace.BasicWorkspaceSpec;

AgentRequest request = AgentRequest.builder()
        .contextSpec(ContextSpec.builder()
                .context(List.of(UserMessageEntity.from("Inspect the working directory"))).build())
        .workspaceSpec(new BasicWorkspaceSpec("local", "D:/projects/example"))
        .build();
```

The local directory must already exist and is checked on every resolution. Its normalized directory and scope determine a stable workspace identity; the framework does not register or delete user directories.

To customize an execution environment, register a `WorkspaceProvider` bean with a unique `type()` and implement `resolve(WorkspaceSpec)` to return your own `Workspace` and `WorkspaceBridge`. `WorkspaceResolver` routes each request to that provider without caching resource records. Providers own container provisioning, reuse, persistence, recovery and cleanup; the framework does not close or destroy the returned workspace when a request completes. The default local provider runs commands on the host without OS sandbox isolation.

The optional `harness-sandbox-windows` module supplies `WindowsWorkspaceProvider` for native Windows dual-account sandbox execution. Register the provider and explicitly select it with `WindowsWorkspaceSpec`; an unprovisioned sandbox fails resolution.

`WorkspaceBridge` implementations provide six operations: `exists`, `createDirectories`, `deleteFile`, `readString`, `writeString`, and `execute`. Writing creates missing files; there is no separate `createFile` operation. `readLines` defaults to splitting the text returned by `readString`, so line parsing does not need a separate environment adapter.

`WorkspaceCommands` takes one `CommandRequest`: raw command text, the shell to run it with, the working directory, the output charset, the deadline and the output budget. Tools pass the original command without adding a shell launcher; each bridge selects and invokes the shell advertised by its workspace's `RuntimeEnvironment`. Quotes, variables, pipelines and line breaks belong to the script and must survive transport unchanged. `ProcessRunner` is the lower-level argv executor used internally by bridges.

A `CommandRequest` has one meaning for every option: a `null` shell means "the workspace default", a `null` timeout means "no deadline", and `maxOutputChars` counts retained characters with `Long.MAX_VALUE` meaning unlimited and `0` meaning "keep nothing". A request that exists can be executed, because construction rejects an empty command, a non-positive timeout and a negative budget.

`ProcessRunner.run(ProcessCommand)` is a stateless convenience API: each call creates an independent `CancellableProcessRunner`. Callers that need cancellation retain their own `CancellableProcessRunner` and call its instance `run(ProcessCommand)`, `start(ProcessCommand)` and `cancel()` methods. Each instance allows one active command and can be reused after that call returns. `ProcessCommand` carries argv plus the same charset, stdin, deadline and budget rules, so both APIs share one stdin, output, timeout and process-tree cleanup implementation and neither exposes positional option lists.

For background execution, `WorkspaceCommands.startCommand(CommandRequest)` returns a `CommandHandler` on Local and Windows sandbox workspaces. Its bounded `outputSnapshot()` contains command text, `isDone()` observes completion, and repeated `await()` calls return the same collected result. Timeout and cleanup run independently of waiting callers. `stop()` returns a `StopResult` only after settlement and propagates cleanup failures. The Windows sandbox implements the same contract through `WindowsSandboxRunner`, which documents the restricted-token policy it applies.

Whether a run may reach paths outside the workspace root is decided by `WorkspaceOptions.accessMode` alone. Custom tools should use the workspace path resolution, `encloses` checks, and the bridge; when a tool uses host file APIs or starts processes directly, the framework does not automatically convert those operations into workspace operations.

## Tool Registration and Permissions

Implement `ToolExecutor.execute(ToolExecution)` and register the `ToolDefinition` as a Spring bean; the starter collects these definitions to build the static `ToolRegistry`. Registering only an executor bean does not generate a tool definition.

```java
import com.summit.core.tool.ConcurrentPolicy;
import com.summit.core.tool.ToolDefinition;
import com.summit.core.tool.ToolExecuteResult;
import com.summit.core.tool.ToolExecutor;
import org.springframework.context.annotation.Bean;

@Bean
ToolDefinition<ToolExecutor> projectInfoTool() {
    return ToolDefinition.<ToolExecutor>builder()
            .id("project_info")
            .name("project_info")
            .description("Returns the working directory of the current project")
            .parametersJsonSchema("{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}")
            .executor(call -> ToolExecuteResult.success(call.getWorkspace().workDir()))
            .timeout(10L)
            .maxOutput(1000)
            .concurrentPolicy(ConcurrentPolicy.CONCURRENT)
            .hasSideEffects(false)
            .build();
}
```

Put the bean method in an application `@Configuration` class, then authorize the tool in the request:

```java
AgentRequest request = AgentRequest.builder()
        .contextSpec(ContextSpec.builder()
                .context(List.of(UserMessageEntity.from("Tell me the current project directory"))).build())
        .toolSpec(ToolSpec.builder().toolList(List.of("project_info")).build())
        .build();
```

- `toolList` is the static tool allowlist; both `null` and an empty list expose no static tools, except the framework kernel tools. `search_tool`, `list_mcp_tools`, `call_tool`, `read_skill` and `compact_context` are declared and admitted regardless of the allowlist, because they are properties of running a loop rather than capabilities the application grants; each is switched off through its own `lingxi.agent.runtime.tool.*.enabled` property instead.
- `deferredTools` is on-demand disclosure: a name listed there is executable but never declared. Its name and one-line description are printed in the per-round `<context>` block under `Deferred Tools`, `search_tool` hands out its schema and `call_tool` calls it, so the model-facing tool list stays what `toolList` says and the prompt prefix cache survives. The per-round blacklist wins over both lists: a forbidden name is callable on no path.
- A tool must already be registered and present in the allowlist. The execution layer still checks permissions; calls that are not found or not authorized return an error result.
- Tool names must be unique within the static registry. An executor returns `success(...)`, `err(...)` or `promise(...)`; the framework fills in the tool call ID and tool definition.
- `timeout` is in milliseconds (`60_000L` is one minute); `<= 0` means no framework execution timeout. `maxOutput` is enforced by the default `LoopInterceptor` (the tool output limiter) through `Tokenizer.truncate`; context compaction results do not go through this truncation.
- A schema constraint is a promise only the framework can keep: the model is told about it, and nothing on its side enforces it. `ToolDefinition.argumentViolations` therefore judges a call against the contract read back from that same schema, and `ToolArgumentContractInterceptor` refuses a broken one before the executor and its timeout start, with an error result naming what to fix. Two records carry the rules: `ToolArgumentsContract` for the call as a whole — an undeclared argument name is rejected where the root declared `additionalProperties: false` — and one `ToolArgumentContract` per property, covering its declared `type`, presence and non-blankness when required, `enum`/`const` membership by JSON value, `minLength`/`maxLength` in code points, `minimum`/`maximum`, and a collection's `items.type`, `minItems`, `maxItems` and `uniqueItems`. A type mismatch is reported alone, without the enum or bound errors it would otherwise drag in. Contracts are derived from `parametersJsonSchema` when the definition is built, so structured `parameters`, a raw schema string and a remote MCP `inputSchema` are all enforced the same way. Arguments are read leniently (a fenced or prose-wrapped object still counts), blank arguments read as an empty object, and note that JSON Schema `required` alone only demands the key exist, so a blank value counts as missing here.
- The structured annotation surface declares only constraints the framework pays out: `ToolArgumentContract.ENFORCED_KEYWORDS` is the closed list, and a test fails as soon as the schema builder emits a keyword that list does not name. Patterns, formats, exclusive bounds, multiples, defaults and nested objects are therefore absent from the annotations — write them into the model-facing `description`, or declare the schema as raw JSON and enforce it in the executor. Only the top level of `additionalProperties` is judged; a nested object's extra keys stay the executor's business. Raw schemas remain free to carry any keyword, since a remote server's `inputSchema` is not ours to narrow.
- `ToolExecution` carries raw JSON arguments, execution/tool call/response identities, the workspace, request attributes, event metadata, Skills configuration, and MCP scope. Parsing beyond the declared contracts, semantic validation, and side effects belong to the executor implementation.
- An executor defaults to `requiresWorkspace() == true`. Tools that only access host resources may explicitly return `false`, for example the Skills resource reader.
- A run ends only when the model answers with no tool calls: the round is committed like any other and no further model round runs. There is no loop-completion tool to call — stating one in the system prompt or declaring it to the model would be a second way to end a run. The completion decision is one point: a cancel/suspend control signal wins, then `onBeforeComplete` (which may suspend or start another round instead of completing).

## Tool Concurrency Policy and Execution Behavior

Tool scheduling and read-only admission are declared orthogonally:

1. **`ToolDefinition.concurrentPolicy`** controls batch concurrency only:

| Policy | Scheduling behavior | Applicable cases |
| --- | --- | --- |
| `CONCURRENT` | May run concurrently with adjacent `CONCURRENT` calls (when `timeout > 0`) | Reads, queries, or self-isolated tools |
| `SERIAL` / `null` | Never runs concurrently; acts as a serial barrier within the batch | File writes, shared-state mutations, interactive prompts, or tools without a concurrency declaration |

2. **`ToolDefinition.hasSideEffects`** controls workspace read-only admission (`WorkspaceAccessMode.READ_ONLY`) and `search_tool`'s `readOnly` flag:

| `hasSideEffects` | `WorkspaceAccessMode.READ_ONLY` | Meaning |
| --- | --- | --- |
| `false` | Allowed (both `CONCURRENT` and `SERIAL`) | Side-effect-free reads, queries, or interactive tools that do not mutate state |
| `true` / `null` (fail-safe default) | Blocked before execution (except framework kernel tools) | Tools that write files, run commands, or mutate external/remote state |

The framework does not verify whether a tool actually has no side effects or isolates its writes.

3. **`ToolDefinition.executionMode`** controls how a call may sit in its tool batch:

| `ToolExecutionMode` | Batch condition | Applicable cases |
| --- | --- | --- |
| `STANDARD` / `null` (default) | Takes part in batches of any size | Ordinary tools |
| `EXCLUSIVE` | Rejected (`REJECTED`) whenever the batch carries more than one call, checked before the policies and the executor | Calls that act on the round itself |

The refusal is per call, not per batch: the batch's other calls still run and stay usable, and the rejection message tells the model to issue that call alone in a round.

### How a Batch Is Executed

All tool calls in a single model response form one batch. `DefaultToolExecutionManager` unwraps any `call_tool` gateway calls first, then splits the batch into **contiguous segments** without ever reordering calls:

- Adjacent calls that exist, declare `ConcurrentPolicy.CONCURRENT`, and have `timeout > 0` are grouped into a concurrent segment (single-call runs execute inline).
- Any call that does not satisfy those conditions (`SERIAL`, `null`, `timeout <= 0`, or missing tool) becomes a single-call serial barrier.
- Segments execute strictly in order: a serial barrier never overlaps with the preceding or following segment. For example, `[read_file, read_file, edit_file, read_file, read_file]` runs the first two reads concurrently, then `edit_file` serially, then the last two reads concurrently.

The Spring default concurrency limit is 5:

```yaml
lingxi:
  tool:
    concurrent-tool-limit: 5
```

Each multi-call concurrent segment is executed in **sequential parallel windows** capped at `concurrent-tool-limit` (clamped to `[1, segment size]`; if `null`, the segment size is used). Within each window, calls start simultaneously and all join before the next window starts; **overflow waits for the next parallel window rather than using a continuously refilling pool**, and `concurrent-tool-limit` caps each segment's peak window independently rather than sharing a single quota across the whole batch. For example, with a 7-call concurrent segment and a limit of 3:

```text
Window 1 (concurrent): call-1, call-2, call-3 -> join
Window 2 (concurrent): call-4, call-5, call-6 -> join
Window 3 (inline):     call-7
Aggregate results in request order, continue the loop
```

Tools run on a separate virtual-thread executor and do not occupy the JVM common pool. Serial calls with a finite timeout are also submitted to virtual threads one by one, while `timeout <= 0` calls run inline on the caller thread. Before launching each window, `ExecutionControlSignal.isCancelRequired()` is checked so a stopped run answers remaining calls immediately with `CANCELLED` without starting new tasks.

### Ordering, Errors, and Concurrency Boundaries

- Results are returned in the order requested by the model so the context can correlate the original tool call; concurrent start/end events may arrive in a different order.
- Regular tool exceptions, timeouts, or rejections are converted into an error result for that tool and by default do not skip other calls in the batch. The framework does not retry tools automatically.
- A run that keeps paying the same wall is stopped instead of burning its budget on it: `ToolFailureGuard` judges each round's results against two budgets. `FAILED` / `TIMED_OUT` count per tool name, and only that same tool succeeding resets the streak. `REJECTED` counts per run, because a refusal — allowlist, permission, arguments that break the tool's own schema — is a verdict on the run rather than on one tool, which is what catches a model that retries with a different target each time. `CANCELLED` neither counts nor resets, and a warning is appended to the offending call's own output rather than sent as a separate message. Both bands share one default water level (warn at 15, stop at 18) while counting differently, and each band is configurable through `lingxi.agent.runtime.tool-failure.error.*` and `lingxi.agent.runtime.tool-failure.rejected.*`: `warn-threshold` and `terminate-threshold`, both required before a band replaces the default, termination strictly above the warning. `AgentConfig.ToolFailurePolicy.DEFAULT_TUNING` is the single place the default lives.
- On timeout it executes `future.cancel(true)` and returns `TIMED_OUT`. Executors should respond to interruption, close network resources, and clean up processes they started; interruption does not mean external side effects have stopped or been rolled back.
- `SERIAL` and `concurrent-tool-limit` only constrain **the batch of this one manager call**. Different executions, even when sharing a workspace, do not thereby obtain a global write lock. Cross-execution mutual exclusion, idempotency, and rate limiting should be implemented by the application or a custom manager.
- Executors, tool interceptors, and event listeners are usually shared beans and must handle concurrent calls; do not rely on request-thread `ThreadLocal` values propagating automatically to virtual threads.
- A tool call's execution runs through the same `LoopInterceptor` chain as the loop phases. `onBeforeToolCall` / `onAfterToolCall` are the round's scope (the whole batch of requested calls); `onBeforeToolExecution` / `onAfterToolExecution` are the scope of one `ToolExecution` — a single call's executor invocation — and they take that object instead of a `LoopContext`. `onBeforeToolExecution(ToolExecution)` runs once the call was admitted, before its timeout starts and before the `ToolCallStartEvent`; returning a result refuses the call — the executor, the call's timeout and the interceptors behind it are skipped, no `ToolCallStartEvent` is emitted and the result is published as `REJECTED`, while `null` admits the call. The framework's own refusals are `ToolArgumentContractInterceptor` (declared argument contracts) and `WorkspaceAccessInterceptor` (read-only workspace tier), ordered at `LoopInterceptor.OUTERMOST + 1` and `+ 2` so neither an approval interceptor that spends the user's attention nor the application's own order band runs ahead of them. Both per-execution hooks can run on a worker thread of a concurrent batch and must not block waiting for human input.
- `onAfterToolExecution(ToolExecution, ToolExecuteResult)` runs after the executor returned, in the reverse of the `order()` chain and on the same thread as its before hook; what it leaves in the result is what the call publishes. `LoopInterceptor.OUTERMOST` is the order to declare when that hook must observe the result every other interceptor has finished with. A hook failure follows `catchErr()` like every other phase — logged and skipped by default — so an interceptor that must not be silently ignored declares `catchErr()` `false`.
- A call carries a one-shot `ToolOutputTruncationTicket`, reachable through `ToolExecution.truncationTicket()` and attached by the default interceptor in `onBeforeToolExecution`. An interceptor that has to see the full output before the budget applies — to persist it, to report its size — consumes the ticket in its own `onAfterToolExecution`. Such a consumer declares an `order()` above `LoopInterceptor.OUTERMOST`, because the default interceptor owns `OUTERMOST` and hooks of equal order follow injection order. Consuming is an observation only: the settled text is written by the default interceptor and never by the consumer, and a context-compaction result stays exempt from the budget whatever a consumer froze. Consumption freezes the clipped result together with the identity of the text it was computed for (length, then SHA-256), so the default interceptor's `onAfterToolExecution` settles the output from that frozen result instead of paying for a second `Tokenizer.truncate`; a text rewritten after consumption is detected by the digest and truncated again, and a rewritten text that now fits the budget is returned unchanged, which makes shrinking idempotent. Consuming the ticket is optional: without it the budget is applied exactly as before. A consumer's own failure is contained by `catchErr()`, so it cannot turn a completed call into a failed one.

Source: [DefaultToolExecutionManager](harness-runtime/src/main/java/com/summit/runtime/tool/DefaultToolExecutionManager.java), [ConcurrentPolicy](harness-core/src/main/java/com/summit/core/tool/ConcurrentPolicy.java).

## Model Protocol Selection

A configuration states its wire format in `ModelConfig.protocol`, and a command states what the call produces. Those two facts select the invoker that answers both, and nothing else: `ModelGateway` routes, a `ModelProvider` builds the model for one protocol, and a `ModelInvokerBinding` wraps that model for one command type. A route that does not exist fails with `NoSuchModelProviderException` naming the protocol, the command and the model interface it needs, instead of being completed from the model name or falling back to another implementation. Media capabilities ship OpenAI only.

| Protocol | Provider beans |
| --- | --- |
| OpenAI | `openAiChatModelProvider`, `openAiImageModelProvider`, `openAiAudioModelProvider` |
| Anthropic | `anthropicChatModelProvider` |

The registries are gone: `modelGateway` is the one routing bean. It is built from every provider bean plus the built-in bindings and any application binding, and it is never mutated, so an application extends routing by registering a provider or a binding and replaces a built-in by defining a bean of the same name. There is no separate "can this protocol drive that command" query: routing answers it, and a caller that cannot route gets the failure that names what is missing.

Every command has its own invoker — `DefaultChatModelInvoker`, `ImageInvoker`, `ImageEditInvoker`, `SpeechInvoker`, `TranscriptionInvoker` — and all of them extend `AbstractInvoker`, which owns retries, interruption, attempt identity and usage settlement. Chat, image generation, image editing and speech additionally share `ChatResponseInvoker`, which settles one call's duration and metrics. A media call carries its own command (`ImageCommand`, `ImageEditCommand`, `SpeechCommand`, `TranscriptionCommand`) instead of a chat request.

Image generation and image editing are two commands over one `ImageModel`: generation reads a prompt, editing also reads the pixels it starts from. `ImageEditCommand` carries an ordered `images` list and an optional `mask`, and `ImageInvoker` / `ImageEditInvoker` decide which of the interface's overloads answers it — one image without a mask, one image with a mask, or `editWithReferences` for several. A command without a reference image fails at construction, so an editing call can never reach a model that has nothing to edit.

```java
ChatResponseEntity edited = modelGateway.invoke(imageConfig, ImageEditCommand.class,
        () -> ImageEditCommand.builder()
                .images(List.of(Image.from(base64, "image/png")))
                .prompt("remove the cable from the desk")
                .build());
```

### Endpoint completion

`ModelConfig.appendEndpoint` decides whether the endpoint is completed from the base URL. It is nullable so every configuration written before it existed keeps working, and it is off by default:

| Value | Behaviour |
| --- | --- |
| `null` / `false` | `base-url` is the complete endpoint and is sent verbatim |
| `true` | `base-url` must end with `/v1`; the operation path is appended before routing |

The path table is the protocol's, not the provider's:

| Protocol | Command | Appended path |
| --- | --- | --- |
| `OPENAI` | `ModelChatCommand` | `/chat/completions` |
| `OPENAI` | `ImageCommand` | `/images/generations` |
| `OPENAI` | `ImageEditCommand` | `/images/edits` |
| `OPENAI` | `SpeechCommand` | `/audio/speech` |
| `OPENAI` | `TranscriptionCommand` | `/audio/transcriptions` |
| `ANTHROPIC` | `ModelChatCommand` | `/messages` |

Completion happens in `ProtocolEndpointProcessor`, one node in the pipeline the gateway runs before it routes. Nothing is appended when the switch is off, and a URL that does not end with `/v1` while the switch is on fails with `NonRetriableModelException` naming the configured URL, the required `/v1` suffix and the endpoint it would have produced — the request is never silently sent to a path nobody configured. An operation the protocol does not serve is left untouched, so routing reports the missing route instead of this step inventing a path. An application adds its own step by registering a `ModelConfigProcessor` bean; the built-in node runs first, so a custom processor sees the completed endpoint.

Streaming is a property of the command, not of the provider: `ModelChatCommand.streaming` selects the streaming entry point of one `ChatModel`, so a single provider serves both shapes. `ChatModel.chat(request)` is required and `chat(request, handler)` is optional, and the handler a streaming attempt needs is a `StreamingModelResponseHandler`, which the runtime decider implements.

OpenAI passes `reasoningEffort` unchanged. Anthropic maps effort to native `output_config.effort` with adaptive thinking on modern Claude models. The levels are the presets of `ReasoningEffortPreset`: `minimal` maps to `low`, `xhigh` maps to `high`, and `none` disables thinking. A preset names a strength; it is not the only value the request layer takes. A strength that names no preset is a custom one — it travels to the endpoint verbatim, and `ReasoningEffortPlan.invalidReason` refuses only what an endpoint cannot take: a blank, whitespace, control character or over-32-character value, and a custom strength on an Anthropic model that derives thinking from a manual budget instead of taking an effort parameter. `AgentRequest.reasoningEffort` (stated as a preset or as a raw string) overrides the strength of the model configuration revision the request references; `ChatAgent` gates the effective value through that same rule before the conversation starts, and the adapter asks it again when it builds the client. Claude 3 and early Claude 4 models use manual thinking budgets (1024/4096/8192/16384 for low/medium/high/max); budgets must be at least 1024 and below `maxTokens`. Opus 4.5 also receives native effort. Explicit `thinkingType` and `thinkingBudgetTokens` override the inferred mode/budget, so custom model aliases and capability differences can be configured without relying on their name.

`sendThinking` controls replay of historical thinking; `returnThinking` controls retention of returned thinking. Neither is a substitute for the provider's reasoning configuration. `AiMessageEntity.attributes` preserves thinking signatures and redacted blocks across execution snapshots and subsequent model rounds. Anthropic usage includes uncached input, cache creation and cache reads in the input total; cache reads remain available as a subcount.

## Human Interaction and Approval Resume

The framework hands execution back to the application using the `PROMISE` tool result. It is a marker meaning "suspend after this round's results are submitted" — not a Java Future, and the framework does not hold a thread waiting for the user.

### Integration Steps

1. Define the tools or the `LoopInterceptor` that require approval. An interceptor that answers `onBeforeToolExecution` saves the pending approval record and returns `PROMISE` before the tool actually executes, avoiding premature side effects; a dedicated questioning tool may also return `PROMISE` directly.
2. The application persists the interaction record: execution ID, original tool call ID, response ID, tool name, arguments, workspace configuration/reference, user identity, pending action, and decision status. `toolMetaData` can be used to render prompts, but the framework does not treat it as a persisted approval record.
3. Listen for the `PROMISED` status on `ToolCallEndEvent` to present the interaction; allow resume only after the execution reaches the `SUSPENDED` checkpoint. Use `RuntimeListener.onExecutionSuspended` to notify the frontend that the checkpoint is ready.
4. After the user answers or approves, the application reads the latest execution snapshot and interaction record and verifies permissions, status, and whether the decision was already processed. Use an application transaction, version check, or atomic claim to prevent processing the same approval twice.
5. Plain questioning: append the user's answer via `ConversationManager.appendUserMessage(execution, answer)`, save, then call `ExecutionControl.resume(execution)`. The original Promise tool result may be kept as a record of the question.
6. Side-effect approval: first call `beginApproval(execution)` to persist the processing state; execute the action from the original record or produce a rejection result, then update the `ToolMessageEntity` corresponding to the original tool call with the actual result and call `finishApproval` to save it. Also complete the application transaction for the interaction record before resuming.
7. `finishApproval(execution, CONTINUE)` saves the execution back to `SUSPENDED`; then `resume(execution)` continues model invocation. If the approved action fails, call `failApproval`; if the application confirms the execution should be cancelled, use `ApprovalOutcome.CANCELLED` to end it and do not resume.

The following interceptor example shows how to request approval. `terminal` is a sample business tool name; replace it with the tool name actually registered. A real application should also persist the application record from step 2 before returning:

```java
import com.summit.core.runtime.loop.LoopInterceptor;
import com.summit.core.tool.ToolExecuteResult;
import com.summit.core.tool.ToolExecution;
import java.util.Map;

@Bean
LoopInterceptor terminalApprovalInterceptor() {
    return new LoopInterceptor() {
        public int order() { return 0; }

        public ToolExecuteResult onBeforeToolExecution(ToolExecution call) {
            if (!"terminal".equals(call.getToolDefinition().name())) {
                return null;
            }
            return ToolExecuteResult.promise("Waiting for user approval of the terminal command", Map.of(
                    "interactionType", "command_approval",
                    "toolCallId", call.getId(),
                    "arguments", call.getArgs()));
        }
    };
}
```

Side-effect approval flow (application pseudocode):

```text
Claim the pending approval record and read the latest SUSPENDED execution
beginApproval(execution)                 // SUSPENDED -> RUNNING, save before performing side effects
Execute the approved action with the original identity, arguments, and workspace, or produce a rejection result
Update the tool message for the original toolCallId in the execution; commit the application interaction result
finishApproval(execution, CONTINUE)      // RUNNING -> SUSPENDED, saves the actual result
Schedule resume(execution) after the application commits    // runs synchronously, may be called by an application worker
```

Do not route an approved action back through the interceptor that always requires approval, otherwise the action returns a Promise again. The application needs an explicit post-approval execution path while preserving the original arguments, permission checks, and workspace validation; do not rely on the model to regenerate the approved action.

### What the Framework Does on Suspend and Resume

- The tool manager executes the entire batch. After one call returns a Promise, **other tools in the same batch still run**, including the serial tail; it is not a signal to stop the remaining tools immediately.
- The loop adds this round's assistant message and all tool results to the context, reports this round's usage, and saves a checkpoint; if a cancellation signal exists it takes priority, otherwise it returns `SUSPENDED`.
- The runtime saves the suspended state, publishes the suspend event, and unregisters this active execution signal. `execute(...)` returns the suspended object and does not schedule a resume automatically.
- `resume` accepts only a `SUSPENDED` object and calls the agent synchronously. Resuming issues a new model request from the saved context; it does not continue from the interrupted Java instruction position, and it does not automatically fulfill the original tool Promise.
- `beginApproval` / `finishApproval` provide state transitions and repository persistence; the default implementation does not handle database claiming, approval permissions, action execution, result message replacement, duplicate request deduplication, or a resume queue.
- `ExecutionControl.suspend(id)` / `cancel(id)` are cooperative control requests for a **running** execution; when they take effect is determined by the runtime boundary and the streaming model handler. Subsequent decisions for an already-suspended object belong to the application.
- The default in-memory repository only prevents the same ID from entering an active loop concurrently; it does not replace approval transactions, distributed locks, or snapshot versioning.

To continue interactions across processes or restarts, implement a persistent `ExecutionRepository` and provide an application interaction table and a resume worker. The default repository is an in-process snapshot that removes snapshots on terminal states; it is not an audit history database.

Source: [ToolExecuteResult](harness-core/src/main/java/com/summit/core/tool/ToolExecuteResult.java), [AgentLoopStepRunner](harness-runtime/src/main/java/com/summit/runtime/loop/AgentLoopStepRunner.java), [ExecutionControl](harness-core/src/main/java/com/summit/core/runtime/loop/ExecutionControl.java).

## Intercepting the Loop Lifecycle

Register one or more `LoopInterceptor` beans; the framework invokes them synchronously in ascending `order()`. It suits injecting external messages, enforcing business decisions, and collecting per-round metrics; pure event presentation usually uses `RuntimeListener`.

```java
import com.summit.core.runtime.loop.InterceptorResult;
import com.summit.core.runtime.loop.LoopContext;
import com.summit.core.runtime.loop.LoopInterceptor;
import com.summit.core.runtime.loop.LoopResult;
import java.util.Map;

@Bean
LoopInterceptor businessLoopInterceptor() {
    return new LoopInterceptor() {
        public int order() { return 100; }

        public InterceptorResult onBeforeModelInvoke(LoopContext context) {
            Map<String, Object> attributes = context.getLoopMessages().getExecution().getAgentRequest()
                    .runtimeParametersOrDefault().getAttributes();
            if (Boolean.TRUE.equals(attributes.get("pauseBeforeModel"))) {
                return InterceptorResult.of(LoopResult.suspended("Waiting for application confirmation"), false);
            }
            // If external messages have been claimed, call context.appendMessage(...) here.
            return InterceptorResult.NONE;
        }
    };
}
```

The `pauseBeforeModel` attribute in the example is application-defined and must be updated or removed before resuming, otherwise the next round suspends again. The framework does not interpret this key.

| Callback | Trigger point | Notes |
| --- | --- | --- |
| `onLoopStart` | Entrance of each round | Called every round, not once per execution |
| `onBeforeModelInvoke` | Before request construction, budget check, and compaction | Append external input here; it participates in this round's budget calculation |
| `onAfterModelInvoke` | After the model returns, before the assistant message is committed | Can inspect the response; when short-circuiting, this round's response is not yet written to the context |
| `onBeforeToolCall` | When tool calls exist, before the whole batch executes | Can stop the entire batch of tool calls |
| `onAfterToolCall` | After the whole batch returns, before Promise/compaction handling and checkpoint commit | Side effects may have occurred, but this round's results are not yet committed |
| `onBeforeToolExecution` | Before the executor of one `ToolExecution` — one call inside the batch — is entered, once it was admitted and before its timeout starts | Refuses that one call instead of the batch; the round's batch is `onBeforeToolCall` |
| `onAfterToolExecution` | After that same executor returned, in the reverse of the `order()` chain | Takes the `ToolExecution` and its result; what it leaves in the result is what the call publishes |
| `onBeforeComplete` | After a final round — a response without tool calls, or a tool round that returned `FINISH` — is committed and checkpointed, before natural completion | `NONE` allows completion; an explicit `CONTINUE` starts another round; suspension keeps the committed reply |
| `onLoopEnd` | When a round that has been entered exits | Triggered on failure, suspension, and normal exit; the return value does not change the loop result |
| `onRunEnd` | When the runtime reaches `COMPLETED` / `CANCELLED` / `FAILED` | Not triggered on suspension; runs before the terminal event, which is delivered through `ExecutionRepository#afterCommit`; notification exceptions are only logged, and the return value does not change the terminal state |

`@AgenticLoopListener` binds a bean method to one phase without implementing the interface: name the `InterceptorType`, a unique `name()`, an `order()` and `catchErr()`. The signature follows the phase — the loop phases take a `LoopContext` and return an `InterceptorResult`, `BEFORE_TOOL_EXECUTION` takes a `ToolExecution` and returns a `ToolExecuteResult`, and `AFTER_TOOL_EXECUTION` takes both and returns nothing. The starter registers those methods at startup next to the `LoopInterceptor` beans.

`InterceptorResult.next` controls delegation within the current interceptor chain. Return `InterceptorResult.NONE` to delegate without changing the phase outcome. Return `InterceptorResult.of(loopResult, false)` for an explicit decision that stops the chain: suspension, cancellation and completion stop the loop. In `onBeforeComplete`, `InterceptorResult.of(LoopResult.continueLoop(), false)` starts another model round without suspending; in earlier control callbacks, `CONTINUE` lets the current round proceed. `next=true` cannot accompany a terminal loop result. If `onAfterToolCall` wants to keep this round's results and suspend, prefer returning `NONE` so the tool's `PROMISE` follows the normal commit path; short-circuiting directly bypasses subsequent message commits.

Use `onBeforeComplete` to postpone completion while waiting for application work such as child agents. Inspect the committed response through `context.getLoopMessages().getResponse()` and return `InterceptorResult.of(LoopResult.suspended("Waiting for child agents"), false)` when needed; do not commit it again. The execution is still `RUNNING` at this point. The runtime checks cancellation/suspension signals before and after this hook, with cancellation taking priority. The application owns delivery and scheduling a resume after the execution becomes `SUSPENDED`.

Round response/tool data remains available through `onLoopEnd` and is then cleared on every exit, including compaction continuation, suspension and failure.

`LoopContext.getRoundContextDelta()` reports how the exiting round changed the execution's message list: `NONE`, `APPENDED` with the index its new tail starts at, or `REWRITTEN` once the list was replaced through `Execution.setMessages` (prompt/context assembly, summary rebuild, pruning, image trimming). It is `null` in every other callback, and it is computed from live execution state on each read — an interceptor that appends inside `onLoopEnd` is therefore visible to the readers after it. Use it for incremental persistence of the in-flight context: write the appended tail, rewrite the baseline after a rewrite. Read it inside `onLoopEnd` only; do not retain it.

`catchErr()` defaults to `true`: the dispatcher logs the exception and continues the chain. Override it to `false` when failures should propagate; exceptions in `onLoopEnd` may fail the execution, and are kept as suppressed exceptions when a primary exception already exists. The runtime's `onRunEnd` notification is always best-effort. The runtime budget is checked independently by `RuntimeBoundaryChecker` and cannot be bypassed by "interceptor continues".

Use `LoopContext.appendMessage(...)` only during the callback on the executing thread; do not save it for asynchronous threads to mutate the context. When receiving messages in parallel, the application should enqueue them first, then claim and append them from the before-model callback.

Source: [LoopInterceptor](harness-core/src/main/java/com/summit/core/runtime/loop/LoopInterceptor.java), [DefaultLoopInterceptorProcessor](harness-runtime/src/main/java/com/summit/runtime/loop/DefaultLoopInterceptorProcessor.java).

## Runtime Events and Persistence

Register `RuntimeListener` beans and override `onPartialText`, `onPartialThinking`, `onAiMessage`, `onToolCall`, `onToolCallOutput`, `onContextUpdate`, and the execution start/resume/suspend/complete/cancel/error callbacks as needed. The framework dispatches synchronously through `RuntimeEventPublisher`; HTTP/SSE, WebSocket, and UI protocols are implemented by the application. Slow listeners block the corresponding calling thread.

`AgentRuntimeParameters.attributes` is for application policy input; `eventMetaData` is correlation information carried into events and the transcript once selected. Correlate model and tool calls using execution ID, response ID, and tool call ID; do not treat event arrival order as context commit order.

- `ExecutionRepository` persists resumable checkpoints and manages cancel/suspend signals for active executions. A persistent implementation should save independent snapshots and implement `afterCommit` correctly so notifications run after the application transaction commits.
- Every terminal notification — `COMPLETED`, `CANCELLED`, `SUSPENDED` and `FAILED` — leaves the runtime through `ExecutionRepository#afterCommit`, after the final snapshot is saved and after the `onRunEnd` interceptors. With a transactional repository the event therefore waits for the surrounding commit, and it stays the last thing the application observes; do not register a nested `afterCommit` from inside that callback, because a registration made during the commit phase is accepted and then never invoked. `ExecutionControl#fail` already returns such a deferred task, so run it instead of wrapping it again.
- `ConversationTranscriptSink` receives model/tool rounds already added to the conversation, suitable for persisting complete display history; copy or serialize mutable messages before returning to prevent later compaction from mutating history objects.
- Transcript and model context serve different purposes: compaction changes `Execution.messages`, while the application may keep a full transcript. Storing external user input remains the application's responsibility.
- `ExecutionFailureObserver` is for compensation observation after a runtime execution failure and does not cover all initialization failures; failures in the workspace/model/MCP preparation phase, before the runtime is entered, must be handled by the application at the call layer.

## MCP and Skills

### MCP

Configure servers in `AgentRequest.mcpConfig`. The default `AgentScopeMcpProvider` opens connections per execution and discovers remote tools; Streamable HTTP and stdio are supported, and the built-in client does not support the legacy SSE transport.

MCP tools live in the request `McpToolScope` and are not registered in the global static `ToolRegistry`. Remote tools are named `mcp_` plus the original name by default; a connection or discovery failure for a single server is logged and that server is skipped. When multiple servers expose tools with the same name, the scope keeps the first one.

Discovery and model visibility are separate: the prompt provides a server summary, `list_mcp_tools` and `search_tool` hand out names and schemas, and every remote call goes through the static `call_tool` gateway. No remote tool is ever declared in the model request's tool list, so the list stays identical round after round and the provider's prefix cache survives discovery. The same gateway carries local tools the request discloses on demand (`ToolSpec.deferredTools`, above). `call_tool`, `list_mcp_tools` and `search_tool` are kernel tools, so they are declared and admitted without an entry in the static `toolList`; remote tools are then admitted at the execution layer by scope membership and do not need to be written into the static allowlist in advance. A `call_tool` invocation is rewritten into the call of the remote tool it names before resolution, so concurrency, timeout, output truncation and tool-call events all report that tool; the model's own transcript keeps the gateway call.

Suspension preserves the MCP scope of that execution, and resuming the same execution reuses the scope; the terminal execution path closes request-owned connections in the scope. The cache lives in the current agent process, so connections are re-established when resuming across restarts. Long suspensions require the application to schedule cancellation or continuation; the framework sets no automatic expiry. Shared connections need a custom `ScopeMcpProvider` / `McpSession`, whose lifecycle is managed by the provider.

### Skills

`SkillConfig` carries one or more host Skills directories, in precedence order; the default loader scans `SKILL.md` metadata under every root and publishes it in the prompt as a catalog of names with summaries, while the actual content is read on demand by `read_skill`. That catalog section is budgeted instead of counted: it may spend one percent of the execution's frozen context window — the window latched at the first loop round and kept in the execution snapshot — so a wider window lists more of the library and a narrower one lists less. The intro is paid for first; each entry then reserves its name and a readable part of its summary (`MIN_DESCRIPTION_TOKENS`, 16 tokens), and the first entry that cannot pay that reserve ends the list rather than being listed bare. The tokens the names and the short summaries leave over reach the longer summaries by water-filling — a summary costing less than an even split keeps its full text and the rest share the ceiling that is left, capped at 250 characters. A window too narrow for the intro and one entry renders no section at all instead of promising a catalog it cannot print. The first root declaring a Skill name owns it and later roots only fill the names still missing, so a bundled catalogue can be overridden entry by entry. Each root is walked up to `maxDepth` levels below it (default `8`), following symbolic links and directory junctions, so a Skill mounted into a root is discovered; a link cycle, a dead link or a directory already scanned through another link is skipped instead of taking the rest of the root down with it.

```java
import com.summit.core.conf.SkillConfig;
import java.nio.file.Path;
import java.util.List;

AgentRequest request = AgentRequest.builder()
        .contextSpec(ContextSpec.builder()
                .context(List.of(UserMessageEntity.from("Review the code using the project Skill"))).build())
        .skillConfig(new SkillConfig(List.of(Path.of("D:/my-skills"), Path.of("D:/skills"))))
        .build();
```

`read_skill` is a kernel tool: it is declared and admitted without an entry in `toolList`. The catalog prints no paths, so the tool takes the skill `name` it published and looks the entry up under the same roots, reading that name with `SkillFrontMatter` — the one parser the catalog itself was built from, so a listed skill is always addressable by the name it was listed under; a `path` stays valid for an entry or a referenced resource. One entry that cannot be read (a dead link, a file without read permission, bytes that are not UTF-8) is logged and skipped instead of failing the lookup for every other name.

The default `SkillResolver` reads the front matter with `SkillFrontMatter` in the core module and needs no Markdown dependency; replacing the `SkillResolver` or `SkillLoader` bean replaces what the catalog publishes and what `read_skill` resolves along with it. `read_skill` is enabled by default in the kernel tools module and can be disabled via `lingxi.agent.runtime.tool.read-skill.enabled`. The default reader accesses the Skills host directories independently of the request workspace and does not execute Skill scripts automatically; a requested path has to resolve inside one of the configured roots or inside a Skill directory discovered below one of them — the directory a Skill mounted through a link really lives in — and anything else, such as a `../../` escape or a link pointing at a host file, is rejected.

### Tool images

A tool result may carry images for the model to look at. The executor builds its text result first and attaches the payload afterwards, so no `success` / `err` / `promise` overload grew another parameter:

```java
return ToolExecuteResult.success("captured 1280x720")
        .withImages(List.of(ToolImage.of(Image.from(base64, "image/png"), "desktop screenshot")));
```

No provider lets a tool message hold pixels, so the runtime delivers them as **one user turn right after the tool batch** (`commitToolRound`). That turn is marked `UserMessageEntity.TOOL_IMAGE` and reads as runtime-authored, so the history search for "the last thing the user said" skips it instead of summarizing the user's real question away. `ToolExecuteResult.getImages()` is deliberately outside `toolMetaData`, `toString()` and every JSON rendering: the events and logs that read those would be flooded by a base64 payload.

The caption is the only text the model gets about an image, so keep it short — the tool's own output already travelled through `toolOutput`. What the injection step decides, once, is:

- **Budget** — `ImageWindow.roundInjectLimit` of the request (`ContextSpec.imageWindow()`), default 7, spent in call order; the surplus is dropped. It is a separate component of the same window that states `maxImages` / `retainImages`, so how many images survive a context trim and how many one round may deliver stay two decisions. The window is read on every delivery: a request revised mid-run takes effect on the next tool round.
- **De-duplication** — an image already in context is not paid for twice.
- **Ceiling** — a payload above `Image.MAX_INLINE_BASE64_LENGTH` (10 MB of base64) is refused rather than decoded, and the same constant drops an oversized image when the context window is trimmed.
- **Degradation** — every dropped image gets a written line saying why, because a silently missing image makes the model answer from imagination instead of refusing.

A model that does not accept image input (`ModelConfig.supportsVision`, where unstated means supported) gets those lines instead of pixels. MCP servers forward image contents only when their own switch is on — the `allowImages` field of the `McpConfig.MCP` entry, off by default, since one screenshot costs tens of thousands of tokens and an unnamed external server must not be able to bill the application for them. A server that did not opt in still gets a line saying how many images were skipped.

An application that refuses image input earlier (a `read_image` tool that fails before reading the file, say) must make that decision from the same fact as `supportsVision`; two sources would let the tool refuse input the runtime happily injects, or the other way round.

The injected turn is part of the conversation, so its images travel in checkpoints and snapshots as base64. That is the cost of keeping a resumed execution's context identical to what the model saw.

## Image Models

Configure image generation independently from chat:

```yaml
lingxi:
  agent:
    model:
      conf:
        image:
          protocol: openai
          base-url: ${IMAGE_GENERATIONS_URL}
          api-key: ${IMAGE_API_KEY}
          model-name: ${IMAGE_MODEL_NAME}
          timeout: 5m
          quality: high
          size: 1024x1024
          count: 1
```

Spring exposes the `modelGateway` bean together with the provider beans. A business service or tool
resolves its own configuration and asks the gateway for the call:

```java
public ImageGenerationService(ModelGateway gateway) {
    this.gateway = gateway;
}

public ChatResponseEntity generate(VisionModelConfig config, String prompt) throws Exception {
    return gateway.invoke(config, ImageCommand.class, () -> ImageCommand.builder()
            .responseId("image-1")
            .prompt(prompt)
            .build());
}

public ChatResponseEntity generateWide(VisionModelConfig config, String prompt) throws Exception {
    return gateway.invoke(config, ImageCommand.class, () -> ImageCommand.builder()
            .responseId("image-2")
            .prompt(prompt)
            .imageOptions(ImageGenerationOptions.builder()
                    .size("1536x1024")
                    .count(2)
                    .build())
            .build());
}
```

Use `com.summit.core.model.ModelGateway`, `com.summit.core.conf.VisionModelConfig`,
`com.summit.core.model.command.ImageCommand`,
`com.summit.core.model.image.ImageGenerationOptions` and
`com.summit.core.conversation.api.ChatResponseEntity`. Without Spring, construct
`DefaultModelGateway` with the providers and bindings of your choice, or construct
`openAi.image.DefaultImageModel` directly with a JDK `HttpClient`, Jackson mapper and
`VisionModelConfig`.
Each call may override `size`, `quality`, and `count` through `ImageGenerationOptions`. Fields are
resolved independently: a non-null request field wins over `VisionModelConfig.imageOptions`; absent
size/quality retain the SDK/server default, and absent count ultimately means one image. Blank
request strings and non-positive counts are rejected. The existing `generate(prompt, n)` overrides
only the count; `generate(prompt)` uses all configured defaults. Connection headers remain in
`ImageOptions.customHeaders` and are not generation specifications.

Image options travel on the invoking command, not on the request. Generation runs through `ImageInvoker`, reached as `gateway.invoker(config, ImageCommand.class)` (or `gateway.invoke(...)` for a single call), which supplies the retries, interruption and usage settlement every model call shares:

```java
ChatResponseEntity response = gateway.invoke(config, ImageCommand.class, () -> ImageCommand.builder()
        .responseId("image-1")
        .prompt("Draw a forest")
        .imageOptions(ImageGenerationOptions.builder().size("1536x1024").build())
        .build());
Image drawn = response.getMeta().getImages().getFirst();
```

`ImageInvoker` drives the image interface and settles usage and metrics. Options travel on the command, so a retry keeps the same specifications; `AgentRequest.modalityOptions` is still carried into the chat request, but no invoker reads it. The configured URL is used verbatim, so a provider serving generation and editing at two paths needs two configurations; a `modelConfigSpec` on the request resolves that exact revision without merging application credentials or image defaults. The binding drives generation only: editing is reached through the `ImageModel` interface itself.

The built-in provider uses a shared HTTP client and resolves the options independently for every call.
Custom image providers implement the corresponding overloads to support per-call overrides.

Applications may replace the `openAiImageModelProvider` bean with one of the same name. No image model is
constructed until a call routes to the provider, so applications without image configuration can still
start. This exposes generation to business code; tools and UI that trigger generation remain
application responsibilities.

Images are returned in `response.getMeta().getImages()`. Usage retains the existing
`TokenUsageEntity` package, nested getters and JSON shape; `TextTokenUsage` and `ImageTokenUsage`
share that base and accumulate all details even across mixed calls. Optional `textTokens` fields
carry provider-reported text breakdowns. Image/text details are already included in the corresponding
input/output totals and must not be added again. Snapshots can restore every count through the
base type without needing a subtype discriminator.

## Audio Models

Speech and transcription are two operations on one contract, and the application invokes both:

```java
public interface AudioModel {
    ChatResponseEntity speech(String text, AudioGenerationOptions options);
    Transcription transcribe(Audio audio, TranscriptionOptions options);
}
```

Speech runs through `SpeechInvoker`, the same wrapper a chat call uses, so retries, interruption and
usage settlement behave identically; the produced bytes land in `response.getMeta().getAudios()` as an
`Audio` carrying `base64Data` and `mimeType`. There is no `lingxi.agent.model.conf.audio.*` property
block: the starter registers `openAiAudioModelProvider` with no configuration of its own, so the caller
supplies the connection in an `AudioModelConfig` of its own:

```java
AudioModelConfig config = AudioModelConfig.builder()
        .protocol(ModelProtocol.OPENAI)
        .baseUrl("https://api.example.com/v1/audio/speech")
        .apiKey(apiKey)
        .modelName("gpt-4o-mini-tts")
        .build();

ChatResponseEntity spoken = gateway.invoke(config, SpeechCommand.class, () -> SpeechCommand.builder()
        .responseId("speech-1")
        .text("Read this aloud")
        .audioOptions(AudioGenerationOptions.builder().voice("coral").responseFormat("mp3").speed(1.25).build())
        .build());
```

`AudioGenerationOptions` carries `voice`, `responseFormat`, `speed` (0.25 - 4.0) and `instructions`;
an absent field keeps the provider's own default. `responseFormat` decides the mime type of the
attachment (`mp3`, the default, and `wav`, `opus`, `aac`, `flac`, `pcm` each map to their own).
Speech reports no token usage, so `getTokenUsage()` stays null instead of claiming an empty one, and a
synthesized payload above `Audio.MAX_INLINE_BASE64_LENGTH` (20 MB of base64) is refused rather than
carried into the conversation. A transcription upload has no such ceiling: it is read, not stored.

Transcription is a direct call, because nothing in the loop reads the text it returns:

```java
Transcription transcript = gateway.invoke(config, TranscriptionCommand.class, () -> TranscriptionCommand.builder()
        .responseId("transcription-1")
        .audio(Audio.from(base64, "audio/webm"))
        .options(TranscriptionOptions.builder().language("zh").build())
        .build());
String text = transcript.text();          // recognized text
Double seconds = transcript.durationSeconds();
TokenUsageEntity usage = transcript.usage(); // token usage when the provider reports that shape
```

Transcription reads inline audio only: `Audio.from(URI)` is a valid value but its URL is not fetched
here. `language`, `prompt` and `responseFormat` are optional and omitted from the request when
unset.

Both modalities share one attachment holder: `AiMessageEntity.getImages()` / `getAudios()` read
`GeneratedAttachments`, `ChatResponseEntity.Meta` carries the same pair, and an `AiMessageEntity`
stored before audio existed (a plain `images` array) still deserializes.

## Model HTTP Clients

The built-in model providers share a JDK HTTP client. Applications can supply their own client
as the Spring bean named `netModelHttpClient`.

```java
@Bean(name = "netModelHttpClient", destroyMethod = "close")
HttpClient netModelHttpClient() {
    return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
}
```

Each model performs one HTTP attempt per call. The runtime invoker applies the request retry
budget. MCP transports have their own HTTP configuration.

## Context Compaction

Compaction runs on a model the request names, never on a configuration of its own. A request that compacts
carries the same `modelConfigSpec` its chat calls use, and the summary either reuses that connection or
uses the independent one the configuration declares:

```java
TextModelConfig request = TextModelConfig.builder()
        .protocol(ModelProtocol.OPENAI)
        .baseUrl("https://api.example.com/v1/chat/completions")
        .apiKey(apiKey)
        .modelName("your-model")
        // Summarize on this same connection.
        .reuseModelForCompaction(true)
        .build();

// Or name a separate endpoint; it speaks the request's protocol.
TextModelConfig withDedicatedCompact = request.toBuilder()
        .reuseModelForCompaction(false)
        .compactModel(new CompactModelConfig(
                "https://api.example.com/v1/chat/completions", compactApiKey, "your-compact-model"))
        .build();
```

A request that does neither fails instead of summarizing on an application-level model. The call
semantics never fall back to the chat model: `ModelBehavior.COMPACT` owns the output budget
(32768) and the thinking flags, otherwise a summary spends its own budget reasoning. An application
that wants different summary semantics supplies its own `RequestCompactModelResolver` bean.

The runtime boundary decides when to compact based on budget and compaction thresholds. `ContextCompacter` decides how to compact; `ContextAttachmentProvider` supplies business state that must be preserved; `Tokenizer` / `TokenEstimator` provide budget calculation and truncation.

The window those thresholds are judged by belongs to the request, not to an application setting: `ContextSpec.contextWindow()` states the input budget, the occupancy ratio that opens the compaction band and how many summarize attempts one trigger window may spend, while `ContextSpec.imageWindow()` states the inline image window. Every component may be left unstated and the framework defaults apply (262144 tokens, 0.95, one attempt; 15 images, half of them retained by a trim, 7 delivered per round). A window that cannot work is rejected where it is built or decoded — a non-positive budget, a ratio outside (0,1), a retention above the ceiling — so no consumer has to interpret one:

```java
AgentRequest request = AgentRequest.builder()
        .contextSpec(ContextSpec.builder()
                .context(context)
                // 128K input budget, trigger at 0.85, two summarize attempts per trigger window.
                .contextWindow(ContextWindow.builder()
                        .inputTokens(131_072)
                        .compactionThreshold(0.85)
                        .summaryAttempts(2)
                        .build())
                // 10 images held, 5 retained by a trim, 3 delivered per tool round.
                .imageWindow(ImageWindow.builder()
                        .maxImages(10)
                        .roundInjectLimit(3)
                        .build())
                .build())
        .build();
```

Every checkpoint reads the window from the execution again (`Execution.contextWindow()` / `imageWindow()`), so an application that revises it while the run is in flight — by replacing the window on its request, or by swapping the whole request — is honoured by the very next `before` / `after` checkpoint. A revised window also reopens the summarize budget: the compaction state remembers the window its verdict was reached under, so a verdict such as "attempts spent" or "summarization closed" does not carry over to a new budget.

When the model proactively calls `compact_context`, that tool must be registered and authorized in the request allowlist. Only a dedicated round with a single successful compaction tool result replaces the context; mixed tool batches keep all ordinary results. The number of consecutive compaction rounds is limited by `lingxi.agent.loop.max-consecutive-compactions` to prevent a compaction loop that cannot converge.

Source: [Core contracts](harness-core/src/main/java/com/summit/core), [Runtime implementation](harness-runtime/src/main/java/com/summit/runtime), [Spring auto-configuration](harness-spring-boot-autoconfigure/src/main/java/com/summit/harness/springbootautoconfigure/config), [LangChain4j Adapter](harness-adapter-langchain4j/src/main/java/com/summit/adapter/langchain4j).
