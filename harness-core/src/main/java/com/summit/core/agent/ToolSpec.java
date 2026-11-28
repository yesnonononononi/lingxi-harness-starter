package com.summit.core.agent;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.extern.jackson.Jacksonized;

import java.util.List;

/**
 * Tool admission specification for one request.
 *
 * <p>{@link #toolList} defines the static model-visible whitelist (kept constant to preserve
 * prompt prefix caching), while {@link #forbiddenTools} dynamically blocks execution per round
 * without mutating model tool declarations.</p>
 *
 * <p><b>The two lists are not one list.</b> A read-only run keeps its write tools in
 * {@link #toolList} and names them in {@link #forbiddenTools} only, so any "may this run use that
 * tool" question must go through {@link #grants(String)} (or {@link #forbids(String)} when only the
 * blacklist matters). Testing membership in {@link #toolList} alone reports a read-only run as
 * writable.</p>
 */
@Data
@Builder
@Jacksonized
@NoArgsConstructor
@AllArgsConstructor
public class ToolSpec {
    /** Optional request-level whitelist of tool names. A {@code null} or empty list exposes no application tools. */
    private List<String> toolList;

    /** Optional per-round blacklist of tool names blocked from execution even when present in {@link #toolList}. */
    @Builder.Default
    private List<String> forbiddenTools = List.of();

    /**
     * Whether {@code names} names {@code toolName}. {@code null} and empty name nothing, {@code null}
     * entries are skipped, and a padded entry still matches after trimming — these lists reach a run
     * from configuration, so one stray blank must not turn into a silent miss.
     *
     * <p>The single place where a name list is matched, so the whitelist, the blacklist and every
     * caller resolving them cannot drift apart.</p>
     */
    public static boolean named(List<String> names, String toolName) {
        if (names == null || toolName == null) {
            return false;
        }
        return names.stream().anyMatch(candidate -> candidate != null && toolName.equals(candidate.trim()));
    }

    /** Whether the per-round blacklist names this tool. */
    public boolean forbids(String toolName) {
        return named(forbiddenTools, toolName);
    }

    /**
     * Whether this run may execute that tool: named by the static whitelist and not blocked by the
     * per-round blacklist.
     *
     * <p>Application tools only: framework kernel tools are never the application's to grant or
     * withhold, which is why they are exempted one layer up, in the tool definition itself.</p>
     */
    public boolean grants(String toolName) {
        return !forbids(toolName) && named(toolList, toolName);
    }
}
