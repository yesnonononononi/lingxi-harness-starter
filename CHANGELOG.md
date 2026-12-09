# Changelog

All notable changes to this project are documented here. This project follows
[Semantic Versioning](https://semver.org/spec/v2.0.0.html); because a large part of its surface is a
Java API consumed by applications, breaking changes are called out in their own section for every
release that has any.

## [Unreleased]

### Breaking changes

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

### Compatibility with stored snapshots

Field removal alone would have broken every execution persisted by a previous version: the JSON
mapper runs with unknown-property detection enabled, so a resume would fail on history the framework
itself wrote. `AgentRequest` therefore ignores `task`, and `AgentRuntimeParameters` ignores
`allowOutsideWorkspace` on read. Old snapshots load unchanged and the retired fields are not written
back. Covered by `ExecutionJsonTest#ignoresRetiredRequestFieldsInLegacySnapshots`, which fails if
either ignore is dropped.

### Added

- Argument contracts declared by a tool's parameter schema are paid out before execution instead
  of being advice the model may ignore. One `ToolArgumentContract` per declared argument carries
  presence and non-blankness for a required argument, `enum`/`const` membership, and a collection's
  `minItems`/`maxItems`/`uniqueItems`; `ToolArgumentContractPolicy` rejects a call that breaks one,
  without entering the executor, its interceptor chain or its timeout, and the error result names
  every violation so the model can correct the call. Contracts are derived from
  `parametersJsonSchema` when the definition is built, so structured `parameters`, a raw schema
  string and a remote MCP `inputSchema` are enforced alike — previously the required list was only
  collected from the annotation, leaving every raw-schema and MCP tool unvalidated. Constraints the
  framework does not enforce (patterns,
  formats, numeric bounds, nested item schemas) stay the executor's business; half-enforcing a JSON
  Schema would promise more than it keeps.
- `ToolInterceptor.OUTERMOST` names the order whose `after` hook must observe the result every other
  interceptor has finished with, which is what the default truncating interceptor always meant by
  `Integer.MIN_VALUE`.

### Changed

- Interceptor ordering is documented once, on `RuntimeInterceptor.order()`, as a single ascending
  sort used by both hooks: a smaller order is closer to the outside of the call, so `pre` runs in
  that order and `after` in reverse. The previous javadoc claimed `-1000` was the lowest legal
  value while the default tool interceptor already returned `Integer.MIN_VALUE`, so the contract
  and the code disagreed.
- `ToolDefinition.requiredArgs` (`String[]`) became `List<ToolArgumentContract> argumentContracts`,
  and `missingRequiredArgs(String)` became `argumentViolations(String)`; a record no longer exposes a
  mutable array, and validation now reads the same declaration the model was shown.

### Fixed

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
