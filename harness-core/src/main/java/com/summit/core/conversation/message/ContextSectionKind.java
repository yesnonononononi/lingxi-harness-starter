package com.summit.core.conversation.message;

/** One renderable slice of the per-round dynamic context block. */
public enum ContextSectionKind {
    MCP,
    SKILL,
    /**
     * Full text of the skills this run preloaded. The {@link #SKILL} section above carries the
     * catalog summaries only; this one is where the instructions themselves sit, so the model does
     * not have to load a skill whose text it was already given.
     */
    SKILL_BODY,
    MEMORY,
    PERMISSION,
    ENVIRONMENT,
    FORBIDDEN_TOOLS
}
