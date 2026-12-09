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

- Declared-required tool arguments are enforced before execution: a call that omits one, or supplies
  it as `null`, an empty string or whitespace, is rejected with an error result naming the missing
  arguments, without entering the executor, its interceptor chain or its timeout
  (`ToolArgumentValidatorPolicy`). The names are read back from the emitted parameter schema, so a
  tool declared through `parameters` and one declaring `required` in `parametersJsonSchema` are
  validated alike. The judgement itself is `ToolDefinition.missingRequiredArgs(String)`, and it is a
  policy rather than a tool interceptor because a `pre` hook cannot return a result.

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
