package com.summit.runtime.compact;

import com.fasterxml.jackson.databind.JsonNode;
import com.summit.core.json.JsonFieldScanner;
import com.summit.core.json.LenientJsonReader;
import lombok.extern.slf4j.Slf4j;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Parses the raw text returned by the context-compaction model into a {@link ContextSummary}.
 *
 * <p><b>Problem.</b> The compaction model is a plain LLM, so its output is not always strictly
 * valid JSON. In practice the model frequently emits:
 * <ul>
 *   <li>unescaped control characters inside strings (raw newlines / tabs) — previously this made
 *       Jackson throw {@code Illegal unquoted character (CTRL-CHAR, code 10)}, which led to a
 *       {@code null} summary and caused {@code DefaultConversationManager#rebuildContext} to
 *       silently skip the rebuild.
 *       The agent loop kept invoking {@code compact_context} without the context ever shrinking,
 *       retrying (and paying tokens) until the model happened to produce parseable output;</li>
 *   <li>JSON wrapped in {@code ```json} fences or surrounded by explanatory prose;</li>
 *   <li>minor quirks such as single-quoted strings, unquoted field names, or trailing commas;</li>
 *   <li>legacy keys like {@code completed[]} / {@code pending[]} that an older prompt instructed
 *       the model to use, instead of the real {@code completed} / {@code pending} fields.</li>
 * </ul>
 *
 * <p><b>Solution.</b> Instead of strict parsing:
 * <ol>
 *   <li>delegate the tolerant read to {@link LenientJsonReader}, which locates the first balanced
 *       JSON object (string/escape aware, tolerating markdown fences and surrounding prose) and
 *       parses it with a lenient mapper that allows unescaped control characters, single quotes,
 *       unquoted field names, trailing commas and comments;</li>
 *   <li>normalize known key aliases ({@code completed[]}/{@code pending[]} etc.) and the
 *       {@code state} value;</li>
 *   <li>reject an agent reply before parsing: tool-call syntax means the model continued the
 *       conversation instead of writing a handoff, and such output usually embeds a JSON argument
 *       object that the tolerant read would otherwise accept as the summary;</li>
 *   <li>if the model did not return a JSON object at all (e.g. a plain-text summary), fall back to
 *       using the raw text as the summary so that {@code rebuildContext} still runs;</li>
 *   <li>never let an unexpected failure escape: every read is best-effort, and a failure degrades to
 *       the raw-text summary instead of to {@code null}. A {@code null} summary skips the rebuild, so
 *       the caller keeps its context and closes model summarization for the execution — local pruning
 *       then handles the next checkpoint instead of paying for the same unusable call again.</li>
 * </ol>
 */
@Slf4j
public final class CompactSummaryResolver {

    private CompactSummaryResolver() {
    }

    /** Upper bound of the fallback summary text (prevents dumping an over-long raw output into the rebuilt session). */
    private static final int MAX_FALLBACK_LENGTH = 20_000;

    /**
     * Resolves the raw compaction-model output into a {@link ContextSummary}.
     *
     * @param rawOutput raw text returned by the compaction model
     * @return the parsed summary; {@code null} when the input is blank or otherwise unusable
     *         (callers should then skip the context rebuild)
     */
    public static ContextSummary resolve(String rawOutput) {
        if (rawOutput == null || rawOutput.isBlank()) {
            log.warn("【context-summary】compact model returned blank output, skip context rebuild");
            return null;
        }
        String trimmed = stripBom(rawOutput.trim());

        // An agent reply, not a handoff: the model answered the transcript and called tools. Checked
        // before parsing because such output usually embeds a JSON argument object, which the tolerant
        // read would happily pick up as the summary. Returning null keeps the history and lets the
        // caller prune instead of replacing the session with one sentence.
        if (looksLikeAgentAction(trimmed)) {
            log.warn("【context-summary】compact model returned agent actions instead of a handoff, "
                    + "skip context rebuild: {}", preview(trimmed));
            return null;
        }

        // Tolerant read: the first balanced JSON object (tolerating ```json fences and prose),
        // with the whole text as a fallback.
        ContextSummary parsed = object(trimmed);
        if (parsed == null) {
            // Second chance only: models use typographic quotes as string delimiters, but the very
            // same characters legitimately occur inside the summary text — normalizing up-front
            // would inject unbalanced quotes into an otherwise perfectly valid JSON.
            String unquoted = normalizeQuotes(trimmed);
            if (!unquoted.equals(trimmed)) {
                parsed = object(unquoted);
            }
        }
        if (parsed != null) {
            return parsed;
        }

        // No parseable JSON object (typically an output truncated by a token budget, or an object
        // whose braces are unbalanced): salvage whatever structured fields are still readable.
        //
        // A salvage failure must never escape: the caller would then fall back to "no summary",
        // the context would keep its full size and the agent loop would call compact_context again
        // and again — the compaction loop this resolver exists to prevent.
        try {
            ContextSummary salvaged = salvage(trimmed);
            if (salvaged != null) {
                log.info("【context-summary】compact model output is not a parseable JSON object, salvaged goal/summary fields "
                        + "from the raw text");
                return salvaged;
            }
        } catch (Exception | StackOverflowError unexpected) {
            // StackOverflowError is listed explicitly: it is an Error, so "catch (Exception)" does not
            // stop it, and a throw here aborts the caller's compaction without closing its telemetry
            // pair. Salvage runs on model output, which is exactly the kind of input that used to
            // drive the field patterns into a stack overflow.
            log.warn("【context-summary】failed to salvage the summary fields of the compact output, "
                    + "falling back to the raw text", unexpected);
        }

        // 3) The model produced no JSON object: use the raw text as the summary so compaction can still proceed
        log.warn("【context-summary】compact model output is not a JSON object, falling back to raw text as summary: {}",
                preview(trimmed));
        return ContextSummary.builder()
                .goal("context compaction")
                .summary(truncate(trimmed))
                .overturned(List.of())
                .unresolved(List.of())
                .completed(List.of())
                .pending(List.of())
                .state("DONE")
                .build();
    }

    // ------------------------------------------------------------------
    // helpers
    // ------------------------------------------------------------------

    /** Maximum length of the raw output preview written to the log. */
    private static final int PREVIEW_LENGTH = 200;

    /**
     * Markers of an agent-style reply. Cheap and deliberately coarse: a summary of tool usage never
     * carries the call syntax itself, while a model that continued the conversation emits it.
     */
    private static final List<String> AGENT_ACTION_MARKERS = List.of("<tool_call", "<invoke", "<function_calls");

    /** Whether the output is the model acting on the conversation rather than summarizing it. */
    private static boolean looksLikeAgentAction(String text) {
        String lower = text.toLowerCase(Locale.ROOT);
        for (String marker : AGENT_ACTION_MARKERS) {
            if (lower.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    /** Parses the first JSON object of the given text; {@code null} when the text holds none. */
    private static ContextSummary object(String text) {
        JsonNode node = LenientJsonReader.readFirstObject(text);
        return node != null && node.isObject() ? toSummary(node, text) : null;
    }

    /** Drops the byte-order mark some models prepend: it breaks both the brace scanner and Jackson. */
    private static String stripBom(String text) {
        return text == null ? null : text.replace('\uFEFF', ' ').trim();
    }

    /**
     * Turns the typographic quotes a model may use as string delimiters (“ ” ‘ ’) into ASCII ones.
     *
     * <p>Only ever applied as a second chance, after the verbatim read failed: the same characters
     * regularly occur <em>inside</em> the summary text (quoted task names, ...), and replacing them
     * there injects unbalanced quotes into an otherwise valid JSON.</p>
     */
    private static String normalizeQuotes(String text) {
        if (text == null) {
            return null;
        }
        return text.replace('“', '"')
                .replace('”', '"')
                .replace('„', '"')
                .replace('″', '"')
                .replace('‘', '\'')
                .replace('’', '\'')
                .trim();
    }

    /**
     * Reads the summary fields straight out of the raw text with a lenient, key-based linear scan
     * ({@link JsonFieldScanner}: a regex for a JSON string body recurses per character and overflows
     * the stack on a long value, which is how salvage used to crash the whole request).
     * Used when the output holds no balanced JSON object at all (truncated output, prose
     * around the fields, ...) so the structured parts are still preserved instead of dumping
     * the whole raw text into the rebuilt context.
     *
     * @return the salvaged summary, or {@code null} when no known field could be read
     */
    private static ContextSummary salvage(String text) {
        String goal = firstQuotedField(text, "goal");
        String summary = firstQuotedField(text, "summary", "summary_text", "content");
        if (goal == null && summary == null) {
            return null;
        }
        return ContextSummary.builder()
                .goal(goal)
                .summary(summary == null ? truncate(text) : summary)
                .overturned(listField(text, "overturned"))
                .unresolved(listField(text, "unresolved"))
                .completed(listField(text, "completed", "completed[]", "completed_tasks"))
                .pending(listField(text, "pending", "pending[]", "pending_tasks"))
                .state(normalizeState(firstQuotedField(text, "state")))
                .build();
    }

    /** First {@code "key": "value"} occurrence of any of the given keys, unescaped. */
    private static String firstQuotedField(String text, String... names) {
        for (String name : names) {
            String value = JsonFieldScanner.readString(text, name);
            if (value != null) {
                return value;
            }
        }
        return null;
    }

    /** First {@code "key": [...]} occurrence of any of the given keys; both quoted and bare items are read. */
    private static List<String> listField(String text, String... names) {
        for (String name : names) {
            List<String> items = JsonFieldScanner.readStringArray(text, name);
            if (items != null) {
                return items.stream().filter(item -> !item.isBlank()).toList();
            }
        }
        return List.of();
    }

    private static String preview(String text) {
        if (text == null) {
            return null;
        }
        String flattened = text.replaceAll("\\s+", " ");
        return flattened.length() > PREVIEW_LENGTH ? flattened.substring(0, PREVIEW_LENGTH) + "..." : flattened;
    }

    private static ContextSummary toSummary(JsonNode obj, String rawFallback) {
        String summary = text(obj, "summary");
        if (summary == null || summary.isBlank()) {
            summary = truncate(rawFallback);
        }
        return ContextSummary.builder()
                .goal(text(obj, "goal"))
                .summary(summary)
                .overturned(textList(obj, "overturned"))
                .unresolved(textList(obj, "unresolved"))
                .completed(textList(obj, "completed", "completed[]", "completed_tasks", "tasks_completed"))
                .pending(textList(obj, "pending", "pending[]", "pending_tasks", "tasks_pending"))
                .state(normalizeState(text(obj, "state")))
                .build();
    }

    private static JsonNode field(JsonNode obj, String... names) {
        for (String name : names) {
            JsonNode node = obj.get(name);
            if (node != null && !node.isMissingNode() && !node.isNull()) {
                return node;
            }
        }
        return null;
    }

    private static String text(JsonNode obj, String... names) {
        JsonNode node = field(obj, names);
        if (node == null) {
            return null;
        }
        return node.isTextual() ? node.asText() : node.toString();
    }

    private static List<String> textList(JsonNode obj, String... names) {
        JsonNode node = field(obj, names);
        List<String> result = new ArrayList<>();
        if (node == null) {
            return result;
        }
        if (node.isArray()) {
            for (JsonNode element : node) {
                if (element.isTextual() && !element.asText().isBlank()) {
                    result.add(element.asText());
                }
            }
        } else if (node.isTextual() && !node.asText().isBlank()) {
            result.add(node.asText());
        }
        return result;
    }

    private static String normalizeState(String state) {
        if (state == null) {
            return null;
        }
        String upper = state.trim().toUpperCase();
        return ("DONE".equals(upper) || "FAILED".equals(upper)) ? upper : null;
    }

    private static String truncate(String text) {
        if (text == null) {
            return null;
        }
        return text.length() > MAX_FALLBACK_LENGTH ? text.substring(0, MAX_FALLBACK_LENGTH) : text;
    }
}
