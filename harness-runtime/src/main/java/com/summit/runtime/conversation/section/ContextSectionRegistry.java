package com.summit.runtime.conversation.section;

import com.summit.core.conversation.message.ContextSectionKind;

import java.util.Collection;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * Which sections this run renders, each paired with the provider that owns it.
 *
 * <p>This is the extension point: the built-in sections are just the default list, and an
 * application adds a section — or replaces a built-in one — by handing over another provider. No
 * caller decides which kinds exist by hand any more, so a new kind cannot be rendered by the
 * assembler while being silently forgotten in one of its callers.
 */
public final class ContextSectionRegistry {

    private final Map<ContextSectionKind, ContextSectionProvider> byKind;

    private ContextSectionRegistry(Map<ContextSectionKind, ContextSectionProvider> byKind) {
        this.byKind = byKind;
    }

    /**
     * The sections a run renders unless the application says otherwise, in render order.
     */
    public static ContextSectionRegistry defaults() {
        return of(List.of(
                new McpToolsSectionProvider(),
                new SkillCatalogSectionProvider(),
                new SkillBodySectionProvider(),
                new MemorySectionProvider(),
                new PermissionSectionProvider(),
                new EnvironmentSectionProvider(),
                new ForbiddenToolsSectionProvider(),
                new DeferredToolsSectionProvider()));
    }

    /**
     * Builds a registry from the given providers.
     *
     * <p>A later provider for a kind replaces an earlier one: that is how an application swaps a
     * built-in section, and the reason registering one never asks this class whether the kind is
     * already known.
     */
    public static ContextSectionRegistry of(Collection<ContextSectionProvider> providers) {
        Map<ContextSectionKind, ContextSectionProvider> byKind = new EnumMap<>(ContextSectionKind.class);
        for (ContextSectionProvider provider : providers) {
            byKind.put(provider.kind(), provider);
        }
        return new ContextSectionRegistry(byKind);
    }

    /** Renders every section that has something to say, in {@link ContextSectionKind} order. */
    public Map<ContextSectionKind, String> render(ContextSectionSources sources) {
        Map<ContextSectionKind, String> sections = new EnumMap<>(ContextSectionKind.class);
        for (ContextSectionProvider provider : byKind.values()) {
            String body = provider.render(sources);
            if (body != null && !body.isBlank()) {
                sections.put(provider.kind(), body);
            }
        }
        return sections;
    }

    /**
     * The heading printed in front of a section body.
     *
     * <p>A kind with no provider is a wiring hole, not an optional section: the body would otherwise
     * be dropped from a block that still claims to carry it, so this fails loudly instead.
     */
    public String headingOf(ContextSectionKind kind) {
        ContextSectionProvider provider = byKind.get(kind);
        if (provider == null) {
            throw new IllegalStateException("No context section provider registered for kind: " + kind);
        }
        return provider.heading();
    }

    /** Every registered provider, in render order. */
    public List<ContextSectionProvider> providers() {
        return List.copyOf(byKind.values());
    }
}
