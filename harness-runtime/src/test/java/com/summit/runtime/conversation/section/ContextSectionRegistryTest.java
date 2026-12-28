package com.summit.runtime.conversation.section;

import com.summit.core.agent.ContextSpec;
import com.summit.core.agent.ToolSpec;
import com.summit.core.conversation.message.ContextSectionKind;
import com.summit.core.conversation.message.ContextSectionMark;
import com.summit.core.conversation.message.UserMessageEntity;
import com.summit.core.mcp.McpToolScope;
import com.summit.core.skill.SkillResume;
import com.summit.core.tool.ConcurrentPolicy;
import com.summit.core.tool.ToolDefinition;
import com.summit.core.tool.ToolExecuteResult;
import com.summit.core.tool.ToolRegistry;
import com.summit.runtime.conversation.ContextDynamicAssembler;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The section set is an extension point, not a closed list: a new section arrives as one more
 * provider, and a registered one replaces the built-in beside it.
 */
class ContextSectionRegistryTest {

    @Test
    void aRegisteredProviderRendersItsSectionWithoutTouchingTheAssembler() {
        List<ContextSectionProvider> providers = new ArrayList<>(ContextSectionRegistry.defaults().providers());
        providers.add(new ContextSectionProvider() {
            @Override
            public ContextSectionKind kind() {
                return ContextSectionKind.FORBIDDEN_TOOLS;
            }

            @Override
            public String heading() {
                return "## Blocked Tools";
            }

            @Override
            public String render(ContextSectionSources sources) {
                return "call_sub_agent";
            }
        });

        UserMessageEntity message = ContextDynamicAssembler.assemble(
                new ContextSectionSources(ContextSpec.builder().build(), McpToolScope.EMPTY, List.of(),
                        null, null, null),
                ContextSectionRegistry.of(providers));

        assertNotNull(message);
        assertTrue(message.text().contains("\n\n## Blocked Tools\ncall_sub_agent\n"), message.text());
        assertEquals(ContextSectionKind.FORBIDDEN_TOOLS, message.contextSections().getFirst().kind());
    }

    @Test
    void deferredToolsRenderNameAndDescriptionWithoutTheSchema() {
        ToolDefinition<?> writeWiki = ToolDefinition.builder()
                .id("write_wiki").name("write_wiki").maxOutput(100).timeout(5L)
                .description("Write a project wiki page\n      with a whole document")
                .parametersJsonSchema("{\"type\":\"object\"}")
                .concurrentPolicy(ConcurrentPolicy.SERIAL)
                .hasSideEffects(true)
                .executor(e -> ToolExecuteResult.success("ok"))
                .build();
        ToolRegistry registry = new ToolRegistry(List.of(writeWiki));
        ToolSpec spec = ToolSpec.builder()
                .toolList(List.of("read_file"))
                .deferredTools(List.of("write_wiki", "delete_wiki"))
                .forbiddenTools(List.of("delete_wiki"))
                .build();

        UserMessageEntity message = ContextDynamicAssembler.assemble(
                new ContextSectionSources(ContextSpec.builder().build(), McpToolScope.EMPTY, List.of(),
                        null, spec, registry),
                ContextSectionRegistry.defaults());

        assertNotNull(message);
        String text = message.text();
        assertTrue(text.contains("\n\n## Deferred Tools\n"), text);
        assertTrue(text.contains("- write_wiki - Write a project wiki page with a whole document"), text);
        assertTrue(text.contains("`search_tool`") && text.contains("`call_tool`"), text);
        assertTrue(text.contains("`scope: [\"local\"]`"), text);
        assertFalse(text.contains("- delete_wiki"),
                "a name this round forbids is listed under Forbidden Tools, not here");
        assertFalse(text.contains("\"type\":\"object\""), "the schema stays behind the lookup");
    }

    @Test
    void preloadedSkillBodiesFollowTheSkillCatalog() {
        UserMessageEntity message = ContextDynamicAssembler.builder()
                .contextSpec(ContextSpec.builder().skillBodies(List.of("[skill: demo]\ncontent")).build())
                .skills(List.of(new SkillResume("demo", "Demo skill", "/skills/demo/SKILL.md")))
                .build();

        assertNotNull(message);
        assertEquals(List.of(ContextSectionKind.SKILL, ContextSectionKind.SKILL_BODY),
                message.contextSections().stream().map(ContextSectionMark::kind).toList());
        assertTrue(message.text().contains("\n\n## Preloaded Skills\n[skill: demo]\ncontent\n"), message.text());
    }
}
