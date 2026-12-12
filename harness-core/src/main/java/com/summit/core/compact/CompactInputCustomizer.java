package com.summit.core.compact;

import com.summit.core.agent.Execution;

import java.util.Comparator;
import java.util.List;

/**
 * Rewrites the compact model's input just before the request is built.
 *
 * <p>{@link ContextAttachmentProvider} only appends application state that must survive compaction.
 * This runs earlier and owns the whole input, so an application can also <b>drop</b> history that
 * does not belong to the session being summarized — a forked session must not fold the session it
 * inherited from into its own handoff — and can add the rules telling the compact model how to
 * classify what remains.</p>
 *
 * <p>Called on the execution thread, once per compaction, for the automatic band only: the
 * {@code compact_context} tool hands the model's own argument in as the history and stays
 * unaffected. A thrown exception fails that compaction.</p>
 */
@FunctionalInterface
public interface CompactInputCustomizer {
    CompactInputCustomizer NONE = (execution, input) -> input;

    CompactInput customize(Execution execution, CompactInput input);

    /** Lower values run first; equal values retain registration order. */
    default int order() {
        return 0;
    }

    static CompactInputCustomizer compose(List<CompactInputCustomizer> customizers) {
        List<CompactInputCustomizer> ordered = customizers.stream()
                .sorted(Comparator.comparingInt(CompactInputCustomizer::order)).toList();
        return (execution, input) -> {
            CompactInput current = input;
            for (CompactInputCustomizer customizer : ordered) {
                current = customizer.customize(execution, current);
            }
            return current;
        };
    }
}
