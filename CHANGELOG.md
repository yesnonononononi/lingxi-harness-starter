# Changelog

All notable changes to this project are documented here. This project follows
[Semantic Versioning](https://semver.org/spec/v2.0.0.html); because a large part of its surface is a
Java API consumed by applications, breaking changes are called out in their own section for every
release that has any.

## [Unreleased]

### Added

- **Skills mounted through a link are discovered and readable; the scan depth is configurable.**
  `SkillEntryScanner` replaces the unbounded `Files.find` walk: it walks each root with
  `Files.walkFileTree(..., FOLLOW_LINKS)` up to `SkillConfig.maxDepth` levels (default `8`), records
  the real directories it scanned so a link cycle ends and two links to one directory are read once,
  and logs-and-skips a dead or unreadable link rather than failing the whole root. Entries are
  ordered by path, so the catalog section renders the same text for the same directory tree and the
  dynamic block is not re-appended because a directory listing changed order. One traversal serves
  both sides: `FileSystemSkillLoader` builds the catalog from it and `ReadSkillTool` takes its
  containment boundary from it — a path now passes when it resolves inside a configured root or
  inside a Skill directory discovered below one of them, which is the directory a Skill mounted
  through a symbolic link or directory junction really lives in. Anything else, a `../../` escape
  or a link pointing at a host file, is still refused. The exemption is the discovered directory,
  not a hard-coded host path, so an application keeps owning which roots it configures. Covered by
  `SkillEntryScannerTest`, `ReadSkillToolTest`, `SkillConversationTest` and
  `SkillConfigJsonTest`.

- **Dynamic-context sections are registered providers, and preloaded skill texts have a section of
  their own.** `ContextSectionProvider` owns a section end to end (`kind()`, `heading()`, `render(sources)`)
  and `ContextSectionRegistry` collects them: the built-in seven are the default list, a provider bean the
  application declares is appended to it, and a provider naming an existing kind replaces that built-in.
  Rendering no longer branches on the kind, so a new section is one more provider instead of an edit in
  three places of the assembler.
  `ContextSectionKind.SKILL_BODY` is the new section: it renders `ContextSpec.skillBodies` — skill full
  texts the application preloaded — right behind the skill catalog, so a skill whose text the model was
  already given needs no `read_skill` round trip. Being a section, it is diffed on its rendered text: an
  unchanged skill text costs nothing, an edited one arrives as one appended block and never invalidates
  the cached prefix. `ContextRebuilder` takes the registry too, so a compaction rebuild prints the same
  headings. Covered by `ContextSectionRegistryTest`.

- **On-demand tool disclosure: `ToolSpec.deferredTools` and one unified `call_tool` gateway.**
  A name in `deferredTools` is executable but never declared: `ToolDefinition.deferredUnder` grants it
  without `ToolDefinition.visibleToModel` admitting it, so declarations stay what `toolList` says and the
  prompt prefix cache survives. `search_tool` returns the schema of such a tool (and of a remote one) and
  marks the hit with the `gateway` it must be called through; a declared tool carries no `gateway`.
  The per-round `<context>` block gains a `Deferred Tools` section — each name with its one-line
  description, never its schema — so a rarely used tool costs no schema tokens every round while the
  model still knows it exists. `ToolGateway` is the single entry (`call_tool`) for both sources: it
  resolves a remote (MCP) tool from the request scope and an on-demand tool from the static registry,
  and refuses a declared built-in or a name outside both lists with a reason the model can act on.
  `DefaultConversationManager` accepts the `ToolRegistry` (optional) so the section can print
  descriptions. Covered by `ToolGatewayTest`, `ToolWhitelistAdmissionTest`, `SearchToolExecutorTest`
  and `ContextSectionRegistryTest`.

### Breaking changes

- **The skill catalog is budgeted by the frozen context window and lists names, not entry paths.**
  `SkillCatalogSectionProvider` may spend one percent of the execution's frozen window
  (`Execution.frozenContextInputTokens()`: latched at the first loop round and kept in the snapshot,
  so a mid-run window revision cannot re-cut a cached body) on its whole section. The intro is paid
  for first; each entry then reserves its name and a readable part of its summary
  (`MIN_DESCRIPTION_TOKENS`, 16 tokens), and the first entry that cannot pay that reserve ends the
  list rather than being printed bare. The tokens the names and the short summaries leave over are
  split by water-filling — a summary costing less than an even split keeps its full text and the
  longer ones share the ceiling left — additionally capped at 250 characters. A window too narrow
  for the intro and one entry renders no section at all, since the wording promised a catalog an
  empty list would contradict. The per-entry `Entry path` line is gone; `read_skill` resolves the
  skill by the name the catalog prints (`name` alone is enough, `path` stays for referenced
  resources), read by `SkillFrontMatter` — the one parser both sides use. `ContextSectionSources`
  gained the `SectionTokenBudget` component (the six-argument constructor still works and takes the
  window the request carries), and `DefaultConversationManager` reads the frozen budget from the
  execution. Covered by `SkillCatalogBudgetTest`, `SkillConversationTest`, `ReadSkillToolTest` and
  the new `ExecutionJsonTest` case.

- **The gateway is `call_tool` now, not `call_mcp_tool`.** One kernel tool serves both undeclared
  sources, so the old name was a lie wherever a local tool went through it: `KernelTools.CALL_TOOL`,
  `CallToolExecutor` (moved to `com.summit.kernel.tools.gateway`) and the
  `lingxi.agent.runtime.tool.call-tool.enabled` property replace their `call-mcp-tool` counterparts, and
  `com.summit.core.tool.ToolGateway` replaces `com.summit.core.mcp.McpToolGateway` (same entry points:
  `NAME`, `DISCOVERY_TOOL`, `resolve`, `unwrap`, `Resolution`, `Target`, `Rejected`). Tool-call records
  written before the rename keep the old name: nothing rewrites history, and only the live call path uses
  the new one.
- **`search_tool` hits say `gateway` (the tool to call through) instead of `remote` (a boolean).**
  The boolean could only answer "is it remote", while the model's actual question is "may I call this
  directly"; `gateway` is that answer and is omitted when the tool is declared.
- **`ContextSectionSources` carries the `ToolRegistry`, and `ContextChangeDiscover.layout` takes the
  sources.** A section that prints a tool's description needs the static registry, so the record gained
  the component (`null` when a caller has none — the entry then prints as `no description`),
  `DefaultConversationManager` accepts `toolRegistry` in its builder, and `layout` now takes
  `ContextSectionSources` instead of rebuilding it from the request and the scope.

- **The model-round budget moved onto the request: `AgentRequest.maxSteps`.** The framework no
  longer holds a process-wide iteration limit. Removed with it: `AgentLoopProperties.maxIterations`
  (`lingxi.agent.loop.max-iterations`), the `AgentConfig.maxIterations` component, and
  `BoundaryChecker`'s `AgentConfig` constructor argument — the round budget was the only thing the
  checker read from that config, while the compaction streak and the tool-failure policy are applied
  where they belong. A request
  states the budget it wants (an unstated one takes `AgentRequest.DEFAULT_MAX_STEPS`, 500 — the
  fallback `AgentConfig` used to apply), and `Execution.create` copies it into the snapshot, so the
  loop reads one source (`Execution.effectiveMaxSteps()`). A checkpoint written before the move
  records no budget and falls back to the budget its request declares, which keeps an in-flight
  execution's budget the same as on its first run. Callers that built `BoundaryChecker` by hand drop
  the config argument; callers that relied on the property state the budget on the request they
  send. Covered by `ExecutionStepBudgetTest` and the loop fixtures whose budgets now travel with
  their requests.

- **The context window moved onto the request: `AgentRequest.contextSpec.contextWindow` /
  `.imageWindow`.** The framework no longer holds an application-level context or image window.
  Removed with it: `AgentLoopProperties.maxTokens` (`lingxi.agent.loop.max-tokens`),
  `ContextCompactToolProperties.modelThreshold` / `maxSummaryAttempts`
  (`lingxi.agent.runtime.tool.context-compact.model-threshold` / `.max-summary-attempts`),
  `AgentImageWindowProperties`, and the `AgentConfig` components `maxTokens`, `squeezeThreshold`,
  `maxSummaryAttempts`, `imageWindow` with its nested types. `ContextUsageReporter`,
  `DefaultContextPruner`, `ContextRebuilder`, `DefaultConversationManager`, `ToolImageInjection`,
  `DefaultTokenAuditor`, `ToolTokenAuditor` and `BoundaryChecker` lost their `AgentConfig` / budget
  constructor parameters. `ContextSpec` states the window instead:
  `ContextWindow(inputTokens, compactionThreshold, summaryAttempts)` and
  `ImageWindow(maxImages, retainImages, roundInjectLimit)`, both self-normalizing records — an
  unstated component takes the framework default (262144 tokens, 0.95, one attempt; 15 images, half
  retained, 7 delivered per round) and an impossible one throws where the request is built or
  decoded. Every checkpoint re-reads the window from the execution, so a request revised mid-run is
  judged by the next one, and `CompactionState.latchedWindow` records the window a verdict was
  reached under, reopening the summarize budget when it changes. The default trigger moved from
  0.85 to 0.95 and the default budget from 102400 to 262144, which rescales
  `ContextUsageMetric.ratio` in `ContextUpdateEvent`; a request that wants the old numbers states
  them. Snapshots written before the move load unchanged: the window decodes as absent and the old
  verdict latch is kept. Covered by `ContextWindowTest`, `ImageWindowTest`, `CompactionStateTest`,
  `ExecutionJsonTest` and `CompactionStateMachineTest`.

**The `execution_finish` kernel tool was removed.** A run ends when the model answers with no tool
calls — the framework no longer declares a loop-completion entry, and the completion decision now
has a single path. Removed with it:

- **`com.summit.core.tool.ExecutionFinishTool`** (the framework definition of that entry) and
  `KernelTools.EXECUTION_FINISH`. `ToolVisibility` no longer appends anything of its own, and
  `ToolExecuteCommand.resolve` no longer answers a name ahead of the registry, so an application that
  declared a tool named `execution_finish` keeps it as an ordinary tool it must allowlist.
- **`ToolResultType.FINISH`**, `ToolExecuteResult.finish(String)` and `ToolExecuteResult.isFinish()`.
  `PROMISE` remains the only result type beyond `NORMAL` and `CONTEXT_COMPACT` that the loop acts on.
  A tool that asked the loop to end has no equivalent left: report the outcome and let the model stop
  calling tools.
- **The `## Execution finish` system prompt section.** Prompts that asserted it byte for byte must
  drop it.
- `ToolExecutionMode.EXCLUSIVE` stays: the batch contract is a general capability of a tool
definition, not a property of the removed entry.

Five dead paths were removed from the request and tool-admission types. Each of them was a second
source of truth or a parameter nothing read, so a caller that set one was silently relying on
behaviour that did not exist. Code that merely *reads* `AgentRequest` is unaffected; code that
constructed these types must be updated as listed.

- **`ToolAccessScope` lost its `allowOutsideWorkspace` component** (now
  `(ToolSpec, McpToolScope, WorkspaceOptions)`). Reading
  `requireAccessScope().allowOutsideWorkspace()` no longer compiles; workspace confinement is
  decided by `WorkspaceOptions.accessMode`, which is still carried here. `ToolAccessScope.UNRESTRICTED`
  keeps its meaning.
- **`ToolExecuteCommand` lost its `allowedTools` component** and its `effectiveToolSpec()` accessor.
  The fallback it existed for never ran in production: the single construction site always passed a
  non-null `toolSpec` as well, so the list was unreachable while most tests exercised only the
  fallback. Use `toolSpec(...)` on the builder and read `requireToolSpec()`.
- **`AgentRuntimeParameters` lost `allowOutsideWorkspace`.** The boolean travelled five layers
  without any policy reading it; `AgentRequest.workspaceOptions.accessMode` is the authoritative
  switch. The 3-argument constructor is gone: construction is `(attributes, eventMetaData)`.
- **`com.summit.core.agent.ImageRequest` was deleted.** It had zero references and shadowed the
  identically named `openAi.image.ImageRequest`, which is the class the image model actually uses.
  Nothing needs to change unless a caller imported the `core.agent` one.
- **`AgentRequest` lost its `task` field**, together with `ContextSectionKind.TASK`, the
  `## Task Manifest` dynamic section and the `tasks` parameter of
  `ContextDynamicAssembler.assemble` / `renderSections`. The field was carried and rendered but never
  drove orchestration, and an application can state the same thing in `contextSpec.systemPrompt` or
  in the user message where it belongs. The round's dynamic block now ends with the last section it
  actually has.
- **`ContextSpec` lost its 2-argument constructor**; use the builder. The previous
  `@JsonIgnoreProperties({"skills"})` was removed as well, so a *new* payload carrying an unknown
  `skills` key is rejected instead of silently dropped.
- **The structured annotation surface lost every constraint the framework could not enforce.**
  `@StringValue` dropped `pattern`, `format` and `defaultValue`; `@IntegerValue` and `@NumberValue`
  dropped `exclusiveMinimum`, `exclusiveMaximum`, `multiple` and `defaultValue`; `@BooleanValue`
  dropped `defaultValue`. Each of them was shown to the model as a constraint that nothing checked,
  and a default in particular would have to rewrite the call, which a read-only admission gate does
  not do. Declarations that used them must either state the rule in `@Value(description = ...)` for
  the model, or move the whole schema to a raw `@Tool(parametersJsonSchema = ...)` and enforce it in
  the executor. The remaining properties are all paid out before the executor runs.
- **`McpToolInvoker` lost two constructors** — `(connection, remoteToolName)` and
  `(connection, remoteToolName, ObjectMapper)`. Both implied "this server's images do not reach the
  model", so any construction site outside `McpToolConverter` silently dropped them. Construction is
  now `(connection, remoteToolName, boolean allowImages)` or
  `(connection, remoteToolName, ObjectMapper, boolean allowImages)`; a caller that used either removed
  shape passes `false` to keep its old behaviour.
- **`McpToolOptions` lost its four-component constructor.** The record gained `allowImages`, so a
  compatible overload would have been the released call shape with the image switch silently `false` —
  the same second source of truth removed from `McpToolInvoker`. Construction is the five-component
  canonical form, normally through `McpToolOptions.withPrefix(prefix, server)`, which reads the
  server's own switch; a caller that used the old shape passes the server's `imagesAllowed()` value.

- **`AgentRequest.imageGenerationOptions` became `modalityOptions`.** Media specifications now travel
  as one holder, `com.summit.core.model.ModalityOptions(image, audio)`, because a second modality
  cannot keep adding a field to `AgentRequest`. `getImageGenerationOptions()` is gone: a caller that
  used `.imageGenerationOptions(...)` passes
  `.modalityOptions(ModalityOptions.builder().image(...).build())`. Old snapshots are read by
  ignoring the retired key (see below).
- **`AiMessageEntity.images` and `ChatResponseEntity.Meta.images` became one
  `GeneratedAttachments` field.** It holds `List<Image> images` and `List<Audio> audios`; reads are
  unaffected because `getImages()` stayed and `getAudios()` is new. Construction changed: the
  `AiMessageEntity` builder takes `attachments(...)` instead of `images(...)`, and its five-argument
  constructor takes `GeneratedAttachments` — the old call becomes
  `new AiMessageEntity(text, thinking, calls, attributes, GeneratedAttachments.ofImages(images))`.
  `setImages(List<Image>)` stays and writes through to the holder, keeping any speech the message
  already carries. `Meta` is written only, never read back, so it has no legacy reader.
- **`ModelConfig` gained a `channel` component.** A media configuration states the channel it serves
  (`ContentType.IMAGE`, `ContentType.AUDIO`); an unset channel means the chat channel, so existing
  builders compile and keep their meaning.

- **`ConcurrentPolicy` narrowed to `CONCURRENT` and `SERIAL`, decoupled from `hasSideEffects`.**
  `ConcurrentPolicy.READ_ONLY`, `SERIAL_MUTATION`, and `ISOLATED_MUTATION` were removed; the enum
  now declares batch concurrency only (`SERIAL` fail-safe default, `CONCURRENT`). Side-effect
  declaration moved to `ToolDefinition.hasSideEffects` (boxed `Boolean`, normalized to `true` when
  omitted) and `@Tool(hasSideEffects = ...)` (default `true`), which now drives
  `WorkspaceAccessMode.READ_ONLY` admission and `search_tool`'s `readOnly` flag via
  `ToolDefinition.readOnly()`. Callers building `ToolDefinition` for side-effect-free tools must
  now pass `.hasSideEffects(false)` explicitly instead of relying on `ConcurrentPolicy.READ_ONLY`.

- **`SkillConfig` exchanged its single `path` for an ordered `paths` list.** A request can now
  carry several host Skill roots: the first root declaring a Skill name owns it and later roots only
  fill the names still missing, so an application can ship a bundled catalogue and still let the
  user's directory override single entries. Callers pass `new SkillConfig(List.of(root))`;
  `read_skill` accepts a path inside any configured root and still rejects everything outside them.

- **One interceptor chain for everything: `RuntimeInterceptor`, `ToolInterceptor` and
  `ToolExecutionPolicy` are gone.** The runtime used to have two unrelated chains — the reflective
  `RuntimeInterceptor<T>` (`InvocationContext`, `InterceptorProcessor`, `DefaultInterceptorProcessor`)
  that wrapped one tool invocation with `pre`/`after`/`onError`, the admission policies that ran
  beside it, and the `LoopInterceptor` chain that drove the loop — with two orders, two exception
  rules and two ways to register. Everything now goes through `LoopInterceptor`, driven by the one
  `LoopInterceptorProcessor` bean: the per-call tool phases are the new hooks
  `onBeforeToolExecution(ToolExecution)` (return a `ToolExecuteResult` to refuse the call, `null` to
  admit it) and `onAfterToolExecution(ToolExecution, ToolExecuteResult)`, and
  `DefaultToolInterceptor` (the `maxOutput` limiter), `ToolArgumentContractInterceptor` (was
  `ToolArgumentContractPolicy`) and `WorkspaceAccessInterceptor` (was `WorkspaceAccessToolPolicy`)
  are three `LoopInterceptor` beans. `DefaultToolExecutionManager` now takes a
  `LoopInterceptorProcessor` instead of a processor plus a policy list, and invokes the executor
  directly rather than through `Method.invoke` — a refusal therefore still skips the executor, the
  `ToolCallStartEvent` and the call's timeout, and a hook failure follows `catchErr()` (logged and
  skipped by default; the old `pre`/`after` hooks swallowed nothing and the old `onError` logged a
  stack for every tool exception). `ToolInterceptor.OUTERMOST` became `LoopInterceptor.OUTERMOST`
  and moved from `Integer.MIN_VALUE` to `Integer.MIN_VALUE + 1`, keeping it behind the framework's
  control-signal guard which owns the minimum; the two refusal interceptors sit at `OUTERMOST + 1`
  (argument contract) and `OUTERMOST + 2` (workspace tier) so nothing an application picks runs
  ahead of them. `InterceptorType` gained `BEFORE_TOOL_EXECUTION` and `AFTER_TOOL_EXECUTION`, so
  `@AgenticLoopListener` binds a bean method to those phases too — its signature takes
  `ToolExecution` and returns `ToolExecuteResult`, or takes both and returns nothing.

### Compatibility with stored snapshots

Field removal alone would have broken every execution persisted by a previous version: the JSON
mapper runs with unknown-property detection enabled, so a resume would fail on history the framework
itself wrote. `AgentRequest` therefore ignores `task`, and `AgentRuntimeParameters` ignores
`allowOutsideWorkspace` on read. Old snapshots load unchanged and the retired fields are not written
back. Covered by `ExecutionJsonTest#ignoresRetiredRequestFieldsInLegacySnapshots`, which fails if
either ignore is dropped. The same rules cover generated media: a payload written by a version that
knew only images stores them under a plain `images` key, which `AiMessageEntity` reads into
`GeneratedAttachments` and never writes back, and a request that still carries
`imageGenerationOptions` is read with that key ignored. Covered by `MediaAttachmentJsonTest` and by
`ExecutionJsonTest#ignoresRetiredRequestFieldsInLegacySnapshots`.

`SkillConfig` reads the retired single-root key back: a snapshot storing `{"path":"..."}` loads as
`paths` holding that one root, instead of failing on an unknown property or silently resuming
without its Skills. Covered by `SkillConfigJsonTest`, which fails if the alias is dropped.

### Added

- `ContextRebuiltEvent` carries the summary text the rebuild was made from. `summary` is the
  rendered summary verbatim — not the continue-after-compaction prompt that `ContextRebuilder`
  appends to it in the rebuilt history, which is protocol text rather than part of the summary — so
  a UI can preview what the compaction produced without reading the session back. In
  `rebuildContext` it is the same string the caller handed in; a blank one rebuilds nothing and
  publishes nothing, so a published event never carries an empty summary. The addition is
  backwards-compatible for consumers: a listener that ignores the field keeps working.
  `ContextChangedReportingTest#aRebuildPublishesItsOwnEventDuringTheCall` pins the text and the
  absence of the prompt.
- An `execution_finish` kernel tool lets the model end the loop explicitly. The executor takes no
  argument and returns a `FINISH` tool result (`ToolExecuteResult.finish(...)`); the loop commits that
  tool round and completes instead of starting another model round. A reply without tool calls still
  completes on its own, and both completions go through one decision point: a tool-failure stop that
  already terminates the round wins, then a cancel/suspend signal, then `onBeforeComplete`, which may
  still suspend or start another round. The entry is a framework constant,
  `com.summit.core.tool.ExecutionFinishTool`: `ToolVisibility` declares it every round — even with a
  null registry, an empty whitelist or a registered definition of the same name, which is dropped
  rather than allowed to stand in for it — and `ToolExecuteCommand.resolve` answers it before the
  registry and the MCP scope, so no bean, switch or replacement can leave the model without a way to
  say it is done. The `## Execution finish` system-prompt section states when to call it, and its
  `ToolExecutionMode.EXCLUSIVE` declaration makes it a call that must be the only one of its batch:
  sharing the batch with another call, or naming it twice, rejects it while the other calls of the
  batch still run. It is a kernel tool, so any `toolList` admits it.
- Message-list replacements are counted per execution and reported to `onLoopEnd`. `Execution`
  advances a runtime-only `messagesGeneration` counter whenever the list is written through
  `setMessages(...)` — the only way to write it — so a non-append rewrite (prompt/context assembly,
  summary rebuild, pruning, image trimming) can never be mistaken for a tail append. The counter
  stays `transient` and out of JSON snapshots, so persisted checkpoints keep carrying only
  `contextRevision` for published context-change facts. `LoopContext.getRoundContextDelta()` exposes
  a `RoundContextDelta` to `onLoopEnd`: `NONE`, `APPENDED` with the index the new tail starts at, or
  `REWRITTEN`. The delta is computed from live execution state on each read and is `null` in every
  other callback and once the end chain returns, so a listener must read it inside `onLoopEnd`. It
  exists for incremental persistence of the in-flight context: write only the appended tail, rewrite
  the baseline after a rewrite. No interceptor in the framework consumes it yet.
- Tool output truncation became observable to interceptors without loosening the budget. Each tool
  call now carries a one-shot `ToolOutputTruncationTicket` — reachable through
  `ToolExecution.truncationTicket()` and attached by the default interceptor in
  `onBeforeToolExecution` — that an interceptor which has to see the full output consumes in its
  `onAfterToolExecution` before the budget applies.
  Consumption freezes the clipped result together with the identity of the text it was computed for
  (length first, SHA-256 when the length matches), so the default interceptor's
  `onAfterToolExecution` reuses that result and the untouched path still pays for exactly one
  `Tokenizer.truncate` call. A text rewritten
  after consumption — a masked secret, a trimmed output — is caught by the digest and truncated
  again, and one that now fits the budget is returned unchanged rather than clipped a second time.
  The ticket stays on the call's own `ToolExecution`, so concurrent calls share nothing, and it is
  dropped together with the execution when an interceptor or executor throws. A consumer's own
  failure is contained by `catchErr()`, so it cannot turn a completed tool call into a failed one.
  No interceptor in the framework consumes a ticket yet — it exists for an application interceptor
  that persists or reports the full output.
- Argument contracts declared by a tool's parameter schema are paid out before execution instead
  of being advice the model may ignore. `ToolArgumentsContract` covers the call as a whole — an
  undeclared argument name is rejected where the root declared `additionalProperties: false`, and
  blank arguments read as an empty object — while one `ToolArgumentContract` per property covers its
  declared `type`, presence and non-blankness when required, `enum`/`const` membership compared as
  JSON values, `minLength`/`maxLength` counted in code points, `minimum`/`maximum`, and a collection's
  `items.type`, `minItems`, `maxItems` and `uniqueItems`. An `integer` is decided by mathematical
  value, so `1.0` passes and `1.5` does not. A type mismatch is reported alone rather than dragging
  in the enum and bound errors it implies. `ToolArgumentContractInterceptor` refuses a call that
  breaks any of this, without entering the executor, the call's timeout or the interceptors behind it,
  and the error result names every violation so the model can correct the call. Contracts are derived from
  `parametersJsonSchema` when the definition is built, so structured `parameters`, a raw schema
  string and a remote MCP `inputSchema` are enforced alike — previously the required list was only
  collected from the annotation, leaving every raw-schema and MCP tool unvalidated.
- `ToolArgumentContract.ENFORCED_KEYWORDS` is the closed list of keywords the annotation surface may
  emit, and `StructuredToolSchemaTest#everyEmittedKeywordIsEnforced` fails as soon as
  `ToolParameterSchemaBuilder` emits one that is not on it. A new annotation property therefore
  cannot reach a model as an unkept promise: it either gains a rule or it does not compile into the
  schema.
- `LoopInterceptor.OUTERMOST` names the order whose `onAfterToolExecution` must observe the result
  every other interceptor has finished with, which is what the default truncating interceptor always
  meant by `Integer.MIN_VALUE`.
- A tool result can now carry images. `ToolExecuteResult.getImages()` / `withImages(List<ToolImage>)`
  hold `ToolImage(image, caption)` pairs; the field is excluded from `toString()`, from every JSON
  rendering and from `toolMetaData` on purpose, because a base64 payload there would flood the logs and
  `ToolCallEndEvent`. A tool executor attaches them after building its text result, so
  `success`/`err`/`promise` keep their signatures. On the framework side, `AgentLoopStepRunner.commitToolRound()`
  delivers them as one runtime-authored user turn right after the tool batch — through
  `ToolImageInjection`, which enforces the per-round budget of `AgentConfig.ImageWindow.roundInjectLimit`,
  de-duplicates against images the model already sees, refuses a payload above
  `Image.MAX_INLINE_BASE64_LENGTH` of base64, and
  writes one line per dropped image so the model is never told less than what happened. A model whose
  `ModelConfig.supportsVision` is `false` gets that line instead of pixels. MCP servers forward image
  contents only when their `McpConfig.MCP.allowImages` is `true`; a server that did not opt in still
  gets a line saying how many images were skipped, instead of an empty answer.
- The per-round image budget is reachable from configuration. `AgentImageWindowProperties` gained
  `roundInjectLimit`, mapped to `lingxi.agent.runtime.image-window.round-inject-limit`, so
  `AgentConfig.ImageWindow.roundInjectLimit` no longer needs a code-defined `AgentConfig` bean to
  change. The knob had shipped as its own setting while the property surface exposed only
  `max-images` and `retain-images`, which left a deployment tuning YAML unable to affect how many
  images one tool round delivers. Unconfigured keeps the default of 7.

- Speech and transcription models. `com.summit.core.model.audio.AudioModel` declares
  `speech(String, AudioGenerationOptions)` and `transcribe(Audio, TranscriptionOptions)`, and
  `openAi.audio.DefaultAudioModel` implements both against `/audio/speech` and
  `/audio/transcriptions`, treating 408/429/5xx as retriable and every other non-2xx as final.
  Speech runs through the runtime: a request whose provider serves the audio channel reads the round's
  last user turn aloud and returns the bytes as an `Audio` attachment in
  `response.getMeta().getAudios()`, with the `mimeType` taken from the requested format.
  `Transcription` carries `text`, `durationSeconds` (the top-level field, otherwise `usage.seconds`)
  and `usage` when the provider reports tokens. Business code reaches the same model through
  `AudioModelProvider` / `ModelProviderRegistry<AudioModel>`; the starter registers
  `DefaultModelProviderNames.DEFAULT_AUDIO` (`default-audio-model`).
- Audio configuration stays in the request instead of the property surface: there is no
  `lingxi.agent.model.conf.audio.*` block, so a call states its connection with
  `AgentRequest.modelProvider` plus `modelConfigSpec`, and its specifications with
  `modalityOptions.audio`. `AudioGenerationOptions` carries `voice`, `responseFormat`, `speed`
  (0.25 - 4.0) and `instructions`; an absent field keeps the provider's own default, and an absent
  `responseFormat` means `mp3`.
- One holder for generated media. `GeneratedAttachments(images, audios)` is what `AiMessageEntity`
  and `ChatResponseEntity.Meta` carry, and `Audio` (inline base64 or a provider URL) sits beside
  `Image` rather than inside it, so `detailLevel` and `revisedPrompt` stay out of speech. An
  oversized inline payload is refused against `Audio.MAX_INLINE_BASE64_LENGTH` (20 MB of base64),
  the same judgement `Image.MAX_INLINE_BASE64_LENGTH` makes, and every serializer sees one placeholder
  line for the whole attachment set.

### Changed

- **`DefaultToolExecutionManager` schedules tool batches by contiguous concurrent segments with
  windowed concurrency caps.** Instead of forcing an entire batch serial whenever one call is
  non-concurrent, `ToolExecutionBatchPlanner` partitions unwrapped calls in order into contiguous
  `CONCURRENT` (`timeout > 0`) segments separated by single-call `SERIAL` barriers without
  reordering. Each multi-call concurrent segment runs in sequential parallel windows bounded by
  `concurrent-tool-limit` (overflow waits for the next parallel window), and `ExecutionControlSignal`
  cancellation is re-checked before each window so remaining calls answer `CANCELLED` immediately
  without starting new tasks.
- The `## Workspace Permission` section explains the access mode instead of only naming it. The
  section used to be a single line, `Access mode: <enum name>`; a model that never saw a definition
  read the identifier as advice and guessed the boundary — unsure whether a workspace-scoped tool
  could reach a path outside, it either attempted the call and got rejected, or routed around the
  tool with a shell command. `ContextDynamicAssembler` now renders the mode on the first line and
  follows it with what the tier permits: read-only keeps reading inside the workspace while every
  write and every mutating tool is refused, read/write confines writes to the workspace and says that
  path-based tools reject a path resolving outside it, full access states that nothing is fenced off
  and absolute paths are accepted. The wording covers the framework's three `WorkspaceAccessMode`
  constants only — an application's own permission menu (approval granularity, plan semantics) is
  not something this section can know about, so it keeps explaining that itself.

- The refusal budget no longer ends a run over one batch of broken calls. Both bands of
  `AgentConfig.ToolFailurePolicy` now start from one water level — `DEFAULT_TUNING`, warn at 15 and
  stop at 18 — where the rejected band used to warn at 2 and stop at 3. The counting rules are
  untouched: errors are still counted per tool name and only that same tool succeeding resets the
  streak, while refusals still accumulate per run, so retrying with a different target cannot escape
  the budget. The old numbers predate `ToolArgumentContractInterceptor`, which refuses every call whose
  arguments break its own schema: a parallel batch of such calls could reach three refusals in a
  single round and cancel a workflow that was merely being corrected. `DEFAULT_TUNING` is now the one
  place the default lives, and each band stays configurable through
  `lingxi.agent.runtime.tool-failure.{error,rejected}.{warn,terminate}-threshold`.

- `UserMessageEntity` answers "who wrote this turn" in one method. `runtimeAuthored()` is true for any
  of the runtime's markers — `COMPACT`, `CONTEXT_CONTRACT` and the new `TOOL_IMAGE` — and
  `authoredByUser()` is its counterpart; `ContextRebuilder`, `DefaultContextPruner` and
  `ContextChangeDiscover` now ask it instead of listing the markers they knew about, so the injected
  image turn can never be mistaken for the user's last statement. Deliberately not named
  `isAuthoredByUser`: the snapshot mapper treats every `get`/`is` accessor as a property, and an older
  reader rejects the unknown field.
- Anthropic requests merge consecutive user-side turns into a single message. Tool images arrive right
  after the tool results, which used to produce two messages with the same role in a row — a shape this
  protocol does not accept.
- The per-round image budget became its own setting. `AgentConfig.ImageWindow` gained the
  `roundInjectLimit` component (default `7`), so how many images one tool round may deliver no longer
  borrows `retainImages`, which only decides how many images survive a context trim. The two were
  coupled because the first implementation had one number at hand, but they answer different
  questions: holding fewer images in context is a cost decision, delivering fewer is about what one
  round should attempt. A caller that tuned one used to move the other. Two-component construction
  still compiles and takes the default.
- One hard ceiling for a single inline image: `Image.MAX_INLINE_BASE64_LENGTH`, 10 MB of base64
  (roughly 7.5 MB decoded). `ToolImageInjection` refuses a payload above it with a written line, and
  `ImageWindowTrimmer` drops a context image above it, so the two paths can no longer disagree about
  what "too large" means — previously the number lived inside the injection step while the trimmer
  only bounded the total. Base64 length is counted rather than decoded bytes on purpose: decoding a
  payload just to reject it pays the cost twice.

- Interceptor ordering is documented once, on `LoopInterceptor.order()`, as a single ascending sort
  used by every hook: a smaller order is closer to the outside of the call, so the before hooks run
  in that order and `onAfterToolExecution` in reverse. The previous javadoc claimed `-1000` was the
  lowest legal value while the default tool interceptor already returned `Integer.MIN_VALUE`, so the
  contract and the code disagreed.
- `ToolDefinition.requiredArgs` (`String[]`) became `List<ToolArgumentContract> argumentContracts`
  and then `ToolArgumentsContract argumentsContract`; `missingRequiredArgs(String)` became
  `argumentViolations(String)`. A record no longer exposes a mutable array, the root-level keywords
  have somewhere to live, and validation now reads the same declaration the model was shown.

- `DefaultSkillResolver` reads front matter with `SkillFrontMatter` in the core module and no
  longer needs CommonMark at runtime: `commonmark-ext-yaml-front-matter` moved to test scope in
  `harness-runtime`, where `SkillFrontMatterAgreementTest` keeps the framework parser and the
  extension in agreement. The `@ConditionalOnClass` gate around the default resolver is gone with
  it, so a Skills request no longer depends on an optional parsing library being on the classpath.
  `SkillFrontMatter` also accepts a leading byte order mark, which the extension did not.

- Media modalities are registered as data. `ModelChannels(media, modalityConfigs)` and
  `ModelChannel<T>(providers, invokerFactory)` let `DefaultRequestModelInvokerFactory` look up the
  channel that serves a provider name instead of branching per modality, and `ChatAgent` resolves an
  image or audio configuration from `modalityConfigs`; a name registered in two channels is rejected
  rather than resolved by order. A new modality is one value object plus one channel.
  The factory gained a five-argument constructor; the three- and four-argument ones still compile and
  mean "no media channels".

### Fixed

- The name lookup of `read_skill` could be taken down by one bad entry, and it read front matter by
  rules of its own — a `...` end marker, a one-space indent or an escaped quote made a skill the
  catalog listed unfindable. `SkillFrontMatter` is now the single reader of `SKILL.md` headers, and
  an entry that cannot be read (a dead link, a file the process may not open, bytes that are not
  UTF-8) is logged and skipped instead of failing the lookup for every other name. A `path` given
  together with a blank `name` no longer prints an empty `name:` line.
- `Execution.frozenContextInputTokens()` latches the window in force again when a snapshot carries a
  frozen budget of zero or less, which used to reach `SectionTokenBudget` and throw out of the
  context assembly, and the field is volatile like the request beside it.
- `SectionTokenBudget.share(ratio)` rejects a share outside (0, 1] instead of quietly computing a
  nonsense ceiling, and the fallback `DefaultTokenizer` is created once rather than per budget.
- The "no workspace" tool error named a field that does not exist (`AgentRequest.workspace`); it now
  points at `AgentRequest.workspaceSpec`.
- `AgentRuntimeParameters` now snapshots `attributes` at construction the same way it already
  snapshotted `eventMetaData`, so mutating the caller's map after the request was built can no longer
  reach the running execution.

### Removed

- `Execution.thinking` and `Execution.maxSteps` were **kept**. An earlier review proposed removing
  them as dead, but both have live readers and writers: `BoundaryChecker.effectiveMaxSteps` derives
  the loop budget from `maxSteps`, and `ModelRequestFactory` reads `thinking` to decide whether to
  request reasoning text. Deleting them would have silently changed loop behaviour.

### Documentation

- README: the workspace section no longer describes `allowOutsideWorkspace`, the tool-authorization
  example uses `toolSpec` instead of a non-existent `toolList` builder method, and the prompt-assembly
  note no longer lists a task section. The tool section now documents `timeout` in milliseconds, which
  is what `@Tool.timeout()` and the execution manager actually read, instead of seconds.
- README: new "Audio Models" section covering the speech path through a request, the direct
  transcription call and the absence of a `lingxi.agent.model.conf.audio.*` block; the image example
  now sets `modalityOptions` instead of the removed `imageGenerationOptions`.

### Known issues

- `ModelConfig.supportsVision` reads "unstated means supported" (`null` counts as supported), and that
  default is the only one safe for existing deployments: treating unstated as unsupported would
  silently switch the feature off for every configuration written before the field existed. The cost
  is that a deployment pointing at a text-only model without stating `supportsVision: false` now
  receives an image turn, and the provider fails the whole round with a 4xx instead of the framework
  degrading. Stating the field on text-only models is the fix; flipping the default is deliberately
  not done in this release because it would break every current vision deployment.
- `ModelConfig.supportsVision` and `McpConfig.MCP.allowImages` are one-way compatible: a configuration
  file written by this version is rejected by an older one, because config parsing detects unknown
  properties. Same policy as the existing `authMode` field — a rollback needs `ignoreUnknown` on the
  reader.
