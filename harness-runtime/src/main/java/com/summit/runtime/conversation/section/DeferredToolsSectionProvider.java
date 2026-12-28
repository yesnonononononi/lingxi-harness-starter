package com.summit.runtime.conversation.section;

import com.summit.core.agent.ToolSpec;
import com.summit.core.conversation.message.ContextSectionKind;
import com.summit.core.tool.ToolDefinition;
import com.summit.core.tool.ToolRegistry;

import java.util.List;
import java.util.Objects;

/**
 * The tools this run discloses on demand: callable, but not served as definitions of their own.
 *
 * <p>Name plus a one-line description, never the parameter schema: what makes a deferred tool worth
 * deferring is that no round pays for its schema, which is the bulk of a definition. The line still
 * has to say what the tool is for — a bare name invites the model to call it on the strength of the
 * name alone instead of looking the schema up first.</p>
 *
 * <p>A name the round forbids is left out; it is listed under Forbidden Tools and is not callable on
 * any path.</p>
 */
public final class DeferredToolsSectionProvider implements ContextSectionProvider {

    private static final String INTRO = """
            The tools below are callable in this run but are not declared as tools of their own, and their
            parameter schemas are deliberately left out of this prompt: look one up with `search_tool` to get
            its schema, passing `scope` with `local` so remote servers stay out of the hits, then call it
            through `call_tool` with that exact name and its arguments. The line after each name says what
            the tool is for — do not guess arguments you have not looked up.
            """;

    @Override
    public ContextSectionKind kind() {
        return ContextSectionKind.DEFERRED_TOOLS;
    }

    @Override
    public String heading() {
        return "## Deferred Tools";
    }

    @Override
    public String render(ContextSectionSources sources) {
        ToolSpec toolSpec = sources.toolSpec();
        if (toolSpec == null || toolSpec.getDeferredTools() == null || toolSpec.getDeferredTools().isEmpty()) {
            return null;
        }
        List<String> names = toolSpec.getDeferredTools().stream()
                .filter(Objects::nonNull)
                .map(String::strip)
                .filter(name -> !name.isEmpty())
                .filter(name -> !toolSpec.forbids(name))
                .toList();
        if (names.isEmpty()) {
            return null;
        }
        ToolRegistry registry = sources.toolRegistry();
        StringBuilder body = new StringBuilder(INTRO);
        for (String name : names) {
            body.append("\n- ").append(name).append(" - ").append(descriptionOf(registry, name));
        }
        return body.toString();
    }

    /**
     * One entry's description from the static registry, on one line and capped like any other list
     * entry. A registry that does not hold the name (or none at all) still prints the entry: the name
     * is the part the model needs to look the tool up.
     */
    private static String descriptionOf(ToolRegistry registry, String name) {
        ToolDefinition<?> tool = registry == null ? null : registry.getTool(name);
        return tool == null ? SectionText.descriptionOrPlaceholder(null)
                : SectionText.descriptionOrPlaceholder(tool.description());
    }
}
