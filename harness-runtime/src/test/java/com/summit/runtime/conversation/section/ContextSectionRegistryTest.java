package com.summit.runtime.conversation.section;

import com.summit.core.agent.ContextSpec;
import com.summit.core.conversation.message.ContextSectionKind;
import com.summit.core.conversation.message.ContextSectionMark;
import com.summit.core.conversation.message.UserMessageEntity;
import com.summit.core.mcp.McpToolScope;
import com.summit.core.skill.SkillResume;
import com.summit.runtime.conversation.ContextDynamicAssembler;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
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
                new ContextSectionSources(ContextSpec.builder().build(), McpToolScope.EMPTY, List.of(), null, null),
                ContextSectionRegistry.of(providers));

        assertNotNull(message);
        assertTrue(message.text().contains("\n\n## Blocked Tools\ncall_sub_agent\n"), message.text());
        assertEquals(ContextSectionKind.FORBIDDEN_TOOLS, message.contextSections().getFirst().kind());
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
