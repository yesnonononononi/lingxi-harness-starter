# LingXi Harness Spring Boot Starter

## Dependency

```xml
<dependency>
    <groupId>io.github.yesnonononononi</groupId>
    <artifactId>lingxi-harness-spring-boot-starter</artifactId>
    <version>1.1.5</version>
</dependency>
```

## Minimal configuration

The built-in provider supports OpenAI-compatible APIs. A basic agent needs only the chat endpoint,
API key and model name:

```yaml
lingxi:
  agent:
    model:
      conf:
        chat:
          base-url: https://api.example.com/v1
          api-key: ${MODEL_API_KEY}
          model-name: your-model
```

When `lingxi.agent.model.conf.compact` is absent, context compaction reuses the complete chat model
configuration. Configure `compact` only when compaction should use a different provider or model.

## Minimal execution

Every request carries its complete message context. The starter includes the `local` workspace provider;
when `workspaceSpec` is absent, execution uses the local process working directory (`user.dir`):

```java
import com.summit.core.agent.AgentRequest;
import com.summit.core.agent.Execution;
import com.summit.core.conversation.message.UserMessageEntity;
import com.summit.runtime.agent.DefaultChatAgent;
import java.util.List;

Execution execution = agent.execute(AgentRequest.builder()
        .messages(List.of(UserMessageEntity.from("Inspect this project")))
        .build());
```

To select another directory, set `.workspaceSpec(new BasicWorkspaceSpec("local", "your project directory"))`
with `com.summit.core.workspace.BasicWorkspaceSpec`. The built-in local provider runs on the host
without OS sandbox isolation. Other execution environments require a custom `WorkspaceProvider`
whose `resolve(WorkspaceSpec)` returns a `Workspace`. Resource persistence, reuse and cleanup belong
to that provider; the framework only routes requests and does not destroy its resources.

No tools are enabled by default. Enable only the capabilities the application needs:

```yaml
lingxi:
  agent:
    runtime:
      tool:
        read-file:
          enabled: true
        edit-file:
          enabled: true
        terminal:
          enabled: true
```

Tool timeout, output limits, execution boundary and system prompt all have defaults.

## Skill resources

The default Skill loader scans one or more host-side directories for `SKILL.md` entries with `name`
and `description` in YAML frontmatter. Set the directories on each request, in precedence order —
the first root declaring a name owns it and later roots only fill the rest. Each root is walked up to
`SkillConfig.maxDepth` levels (default `8`), following symbolic links and directory junctions, so a
Skill mounted into a root is found while a link cycle or dead link costs only that one path.
`read_skill` is a kernel
tool and needs no entry in the tool whitelist:

```java
AgentRequest.builder()
        .messages(List.of(UserMessageEntity.from("Review this project")))
        .skillConfig(new com.summit.core.conf.SkillConfig(
                List.of(java.nio.file.Path.of("D:/my-skills"), java.nio.file.Path.of("D:/skills"))))
        .build();
```

The system prompt lists skill names with summaries and explains how to load them. The catalog
section is budgeted by token, not by entry count: it may spend one percent of the execution's
frozen context window on its whole body. The intro is paid for first, then an entry reserves its
name and a readable part of its summary, so a listed skill arrives with enough summary to match a
task against and the first entry that cannot pay that reserve ends the list. What short
summaries do not use flows to the longer ones, capped at 250 characters; a window too narrow for the
intro and one entry renders no section at all. `read_skill` accepts the published `name` (or an
entry/resource `path`), reads the entry or referenced text files, and returns their containing
directory for resolving further references. The name is read with the same parser that built the
catalog, so a listed skill stays addressable by it; one unreadable entry is skipped rather than
failing the lookup. Relative paths start at the first Skill root that has
the file. The default reader uses the host filesystem independently of the execution workspace and
accepts a path that resolves inside a configured root or inside a Skill directory the scan found
below one of them — the directory of a Skill mounted through a link — and rejects everything else,
including symbolic links that escape. It does not execute scripts.

```yaml
lingxi:
  agent:
    runtime:
      tool:
        read-skill:
          enabled: true
          max-output: 20000
          timeout: 10s
```

These are the defaults. Setting `enabled: false` removes the reader; the application should then
omit Skill configuration from requests or provide its own reading capability. A custom
`SkillResolver` or `SkillLoader` bean replaces metadata parsing or discovery — and with it the names
the catalog publishes and `read_skill` resolves. The default resolver parses front matter itself and
needs no Markdown dependency; no other bean is required for Skill requests to work. For custom resource
storage, provide a `ToolDefinition` bean named `readSkillToolDefinition`, retaining the `read_skill`
name and `name`/`path` arguments, to replace the reader.

## MCP: connect, discover and register

Enable MCP to create Streamable HTTP clients from configuration. After singleton initialization,
the starter discovers their tools and registers them in the existing `ToolRegistry` before the
application becomes ready. No separate Agent execution path is needed.

```yaml
lingxi:
  mcp:
    enabled: true
    servers:
      github:
        url: https://api.githubcopilot.com/mcp/
        headers:
          Authorization: "Bearer ${GITHUB_MCP_TOKEN}"
          X-MCP-Readonly: "true"
          X-MCP-Tools: "get_me,get_file_contents,pull_request_read"
        initialization-timeout: 15s
        execution-timeout: 60s
        max-output: 20000
```

Supply a GitHub PAT through `GITHUB_MCP_TOKEN`. The remote endpoint and headers are described in
the [GitHub MCP server configuration guide](https://github.com/github/github-mcp-server/blob/main/docs/server-configuration.md).
The token belongs to this application-wide connection; all agents granted these tools use its permissions.

Tools are registered as `github_get_me`, `github_get_file_contents`, etc. Add these names to an
Agent's `toolList` when it has an explicit whitelist. The original tool name is sent to the server.
`tool-name-prefix` overrides the default `<server-key>_` prefix; duplicate registered names fail
startup rather than overwrite local tools. Each server can be disabled with `enabled: false`.
`transport` defaults to `streamable-http`; other transports are not configured by this starter yet.

The SDK execution timeout defaults to 60 seconds. The runtime timeout is rounded up to whole
seconds with a further five-second guard. A timeout does not guarantee that a remote operation
was rolled back. Tool outputs use the existing runtime truncation, with a default budget of 20,000.

MCP is disabled by default. When enabled, application-defined `ScopeMcpProvider` beans are also
discovered and registered. Override the `McpClientFactory` bean to customize configured client
creation. Configured clients are closed on application shutdown; custom providers own their
connections. Invalid connection configuration fails startup; connection/discovery failures are
logged and skipped so local tools and other servers remain available. Restart to retry discovery
or apply changed configuration; automatic registry refresh is not implemented.

This initial integration keeps the existing conservative `SERIAL` policy and `hasSideEffects = true`
default for MCP tools. The GitHub read-only header restricts the remote service, but does not mark
the local tool definition as side-effect-free (`readOnly`). Applications that filter tools by that
flag must account for this before offering MCP tools in a read-only Agent mode.
