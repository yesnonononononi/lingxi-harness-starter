package com.summit.runtime.conversation.section;

import com.summit.core.conversation.message.ContextSectionKind;
import com.summit.core.mcp.McpResume;

import java.util.List;

/**
 * The remote-tool résumés: which MCP servers are in force and how to reach their tools.
 *
 * <p>No remote tool is ever declared as a definition of its own, so this section is the only place
 * the model learns that a server exists and that its schemas are fetched on demand.
 */
public final class McpToolsSectionProvider implements ContextSectionProvider {

    private static final String INTRO = """
            Remote tools are hosted by MCP servers; the counts below are how many each one contributed.
            They are never declared as tools of their own and their parameter schemas are deliberately
            left out of this prompt: call `list_mcp_tools` with a server name to list that server's tools
            (name and description), or `search_tool` with `keyword` or `keywords` to get tool schemas directly
            — add `scope` with entries `mcp:<server name>` to search only the servers you name — then call
            them through `call_tool`. A server holding more tools than one listing shows is listed in
            successive windows: pass `start` and `end` to read a later one, and keep going while the result
            reports `hasMore`.
            """;

    @Override
    public ContextSectionKind kind() {
        return ContextSectionKind.MCP;
    }

    @Override
    public String heading() {
        return "## MCP Tools";
    }

    @Override
    public String render(ContextSectionSources sources) {
        List<McpResume> mcps = sources.scope().resumes();
        if (mcps.isEmpty()) {
            return null;
        }
        StringBuilder body = new StringBuilder(INTRO);
        for (McpResume mcp : mcps) {
            body.append("\n- ").append(mcp.name())
                    .append(" - ").append(SectionText.descriptionOrPlaceholder(mcp.description()))
                    .append(" - ").append(mcp.toolCount()).append(" tools");
        }
        return body.toString();
    }
}
