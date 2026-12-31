package com.summit.runtime.skill;

import com.summit.core.agent.AgentRequest;
import com.summit.core.agent.ContextSpec;
import com.summit.core.agent.ContextWindow;
import com.summit.core.agent.Execution;
import com.summit.core.compact.ContextAttachmentProvider;
import com.summit.core.conf.SkillConfig;
import com.summit.core.conversation.message.UserMessageEntity;
import com.summit.core.mcp.McpToolScope;
import com.summit.runtime.conversation.ContextDynamicAssembler;
import com.summit.runtime.conversation.DefaultConversationManager;
import com.summit.runtime.prompt.SystemPromptAssembler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import com.summit.core.conversation.CheckpointSaver;

class SkillConversationTest {
    @TempDir Path root;

    @Test
    void promptListsNamesWithSummariesAndNeverPaths() throws Exception {
        Path entry = root.resolve("review/SKILL.md");
        Files.createDirectories(entry.getParent());
        Files.writeString(entry, "---\nname: review\ndescription: Review source\n---\nRead references/check.md");
        Path invalid = root.resolve("invalid/SKILL.md");
        Files.createDirectories(invalid.getParent());
        Files.writeString(invalid, "# No metadata");
        String prompt = start(new FileSystemSkillLoader(new DefaultSkillResolver()), new SkillConfig(List.of(root)));
        assertTrue(prompt.contains("review: Review source"));
        assertFalse(prompt.contains(entry.toAbsolutePath().toString()),
                "the catalog publishes names; the entry is addressed by name");
        assertTrue(prompt.contains("`read_skill`"));
        assertFalse(prompt.contains("No metadata"));
    }

    @Test
    void invalidConfiguredDirectoryIsAnErrorRatherThanAnEmptyCatalog() {
        assertThrows(IllegalArgumentException.class, () -> start(
                new FileSystemSkillLoader(new DefaultSkillResolver()), new SkillConfig(List.of(root.resolve("absent")))));
    }

    @Test
    void earlierRootOwnsASkillNameAndLaterRootsOnlyFillTheRest() throws Exception {
        Path user = Files.createDirectories(root.resolve("user"));
        Path bundled = Files.createDirectories(root.resolve("bundled"));
        writeSkill(user, "review", "User review");
        writeSkill(bundled, "review", "Bundled review");
        writeSkill(bundled, "commit", "Bundled commit");

        String prompt = start(new FileSystemSkillLoader(new DefaultSkillResolver()),
                new SkillConfig(List.of(user, bundled)));

        assertTrue(prompt.contains("review: User review"));
        assertFalse(prompt.contains("Bundled review"));
        assertTrue(prompt.contains("commit: Bundled commit"));
    }

    @Test
    void aRootThatDoesNotExistFailsEvenWhenAnotherRootIsUsable() throws Exception {
        Path usable = Files.createDirectories(root.resolve("usable"));
        writeSkill(usable, "review", "User review");

        assertThrows(IllegalArgumentException.class, () -> start(
                new FileSystemSkillLoader(new DefaultSkillResolver()),
                new SkillConfig(List.of(usable, root.resolve("absent")))));
    }

    @Test
    void aSkillDeeperThanTheConfiguredDepthStaysOutOfTheCatalog() throws Exception {
        Path skillsRoot = Files.createDirectories(root.resolve("depth"));
        writeEntry(skillsRoot.resolve("one/nested/deep/SKILL.md"), "deep", "Deep skill");

        assertFalse(start(new FileSystemSkillLoader(new DefaultSkillResolver()),
                new SkillConfig(List.of(skillsRoot), 3)).contains("deep: Deep skill"));
        assertTrue(start(new FileSystemSkillLoader(new DefaultSkillResolver()),
                new SkillConfig(List.of(skillsRoot), 4)).contains("deep: Deep skill"));
    }

    @Test
    void missingParserIsAllowedForPlainRequestsButReportedForSkillRequests() {
        FileSystemSkillLoader loader = new FileSystemSkillLoader(null);
        assertFalse(start(loader, null).contains("Skill Prompt"));
        IllegalStateException failure = assertThrows(IllegalStateException.class,
                () -> start(loader, new SkillConfig(List.of(root))));
        assertTrue(failure.getMessage().contains("SkillResolver"));
    }

    @Test
    void revisingTheWindowMidRunDoesNotRecutTheCatalog() throws Exception {
        writeSkill(root, "review", "Review source ".repeat(40));
        DefaultConversationManager conversations = DefaultConversationManager.builder()
                .tokenizer(new com.summit.runtime.conversation.DefaultTokenizer())
                .contextAttachmentProvider(ContextAttachmentProvider.NONE)
                .promptAssemblerFactory(SystemPromptAssembler::new)
                .skillLoader(new FileSystemSkillLoader(new DefaultSkillResolver()))
                .build();
        ContextSpec spec = ContextSpec.builder()
                .context(List.of(UserMessageEntity.from("review")))
                .contextWindow(ContextWindow.builder().inputTokens(200_000).build())
                .build();
        Execution execution = Execution.create(AgentRequest.builder()
                .contextSpec(spec).skillConfig(new SkillConfig(List.of(root))).build(), "test");

        conversations.startConversation(execution, null, McpToolScope.EMPTY, CheckpointSaver.NONE);
        String block = contextBlockOf(execution);
        assertTrue(block.contains("review: Review source"), block);
        int messages = execution.getMessages().size();

        // The application moves the window mid-run: compaction judges by the new value, the catalog must not re-cut.
        spec.setContextWindow(ContextWindow.builder().inputTokens(4_000).build());
        conversations.startConversation(execution, null, McpToolScope.EMPTY, CheckpointSaver.NONE);

        assertEquals(messages, execution.getMessages().size(),
                "a revised window must not append another context block");
        assertEquals(block, contextBlockOf(execution), "the catalog stays byte-identical for the whole run");
    }

    private static String contextBlockOf(Execution execution) {
        return execution.getMessages().stream()
                .filter(UserMessageEntity.class::isInstance)
                .map(com.summit.core.conversation.message.Message::text)
                .filter(text -> text.startsWith(ContextDynamicAssembler.LABEL))
                .findFirst().orElseThrow();
    }

    private void writeSkill(Path root, String name, String description) throws Exception {
        writeEntry(root.resolve(name).resolve("SKILL.md"), name, description);
    }

    private void writeEntry(Path entry, String name, String description) throws Exception {
        Files.createDirectories(entry.getParent());
        Files.writeString(entry, "---\nname: " + name + "\ndescription: " + description + "\n---\nbody");
    }

    private String start(FileSystemSkillLoader loader, SkillConfig config) {
        DefaultConversationManager conversations = DefaultConversationManager.builder()
                .tokenizer(new com.summit.runtime.conversation.DefaultTokenizer())
                .contextAttachmentProvider(ContextAttachmentProvider.NONE)
                .promptAssemblerFactory(SystemPromptAssembler::new)
                .skillLoader(loader)
                .build();
        AgentRequest request = AgentRequest.builder()
                .contextSpec(ContextSpec.builder()
                        .context(List.of(UserMessageEntity.from("review")))
                        .build())
                .skillConfig(config).build();
        Execution execution = Execution.create(request, "test");
        conversations.startConversation(execution, null, McpToolScope.EMPTY, CheckpointSaver.NONE);
        return execution.getMessages().stream()
                .filter(UserMessageEntity.class::isInstance)
                .map(com.summit.core.conversation.message.Message::text)
                .filter(text -> text.startsWith(ContextDynamicAssembler.LABEL))
                .findFirst().orElse("");
    }
}
