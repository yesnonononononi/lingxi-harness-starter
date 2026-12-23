package com.summit.core.conf;

import com.summit.core.model.ModelProtocol;
import com.summit.core.utils.TextUtil;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * What a reasoning-effort level actually means on one concrete model.
 *
 * <p>{@link ReasoningEffortPreset} holds the thinking levels the framework gives semantics to; a
 * strength that names no preset is a custom strength the caller chose, and it travels to the
 * endpoint verbatim. The preset semantics are not shared across protocols either: Anthropic folds {@code xhigh}
 * into {@code high} (and {@code minimal} into {@code low}) and expresses effort as a thinking
 * budget or an {@code output_config.effort}, while OpenAI-compatible endpoints take the value
 * verbatim. The declared {@code ModelProtocol} decides that and nothing else does — a model name
 * never picks the branch; the version in the name only says which shape Anthropic's own side takes
 * (a manual budget or adaptive effort). Keeping that knowledge in one place — here — lets the
 * adapter, the business layer and the UI agree instead of each carrying a copy that drifts. See
 * {@code AnthropicModelSettings}, which no longer owns any mapping of its own.</p>
 */
public final class ReasoningEffortPlan {

    /** Every preset a request may name, weakest first. */
    public static final List<ReasoningEffortPreset> PRESETS = List.of(ReasoningEffortPreset.values());

    /** Longest custom strength the request layer accepts. */
    public static final int MAX_STRENGTH_LENGTH = 32;

    /**
     * Output limit a selection has when it states none.
     *
     * <p>The validators and the adapter read the same number: before, an unstated limit skipped the
     * budget check here while the adapter quietly built with 32768.</p>
     */
    public static final int DEFAULT_MAX_TOKENS = 32768;

    private ReasoningEffortPlan() {
    }

    /**
     * The tier and version every Claude name carries, in either naming shape:
     * {@code claude-3-5-sonnet-20241022} and {@code claude-sonnet-4-6} read as 3.5 and 4.6.
     *
     * <p>The word group keeps the tier of the names that state it before the version
     * ({@code claude-opus-4-5}); a tier word after the version ({@code claude-3-5-sonnet}) leaves the
     * group empty, so a new tier is still a word in the name rather than a branch of its own.</p>
     */
    private static final Pattern CLAUDE_VERSION = Pattern.compile("claude((?:-[a-z]+)*)-(\\d+)(?:-(\\d+))?.*");
    /** First generation that accepts {@code thinking.type=adaptive}; everything below is a manual budget. */
    private static final int ADAPTIVE_MAJOR = 4;
    private static final int ADAPTIVE_MINOR = 6;
    /** Tier and generation that take a native effort parameter on top of a manual budget. */
    private static final String NATIVE_EFFORT_TIER = "-opus";
    private static final int NATIVE_EFFORT_MAJOR = 4;
    private static final int NATIVE_EFFORT_MINOR = 5;

    /**
     * Whether effort has to be expressed as an Anthropic thinking budget / native effort.
     *
     * <p>Decided by the declared protocol alone. A model name says nothing about the wire format:
     * routing on one sends a correctly configured request down the wrong branch the day a model is
     * renamed or reached through a relay alias.</p>
     */
    private static boolean isAnthropic(ModelProtocol protocol) {
        return protocol == ModelProtocol.ANTHROPIC;
    }

    /**
     * Models whose thinking is expressed as a manual token budget — everything older than the
     * adaptive generation, dated snapshots included.
     *
     * <p>Decided by the version in the name alone; a name with no readable Claude version is not a
     * manual-thinking model, which keeps an unclassifiable name from matching by accident.</p>
     */
    public static boolean manualThinking(String modelName) {
        int[] version = claudeVersion(modelName);
        return version != null && compare(version, ADAPTIVE_MAJOR, ADAPTIVE_MINOR) < 0;
    }

    /**
     * Whether the model belongs to the generation that expresses thinking as adaptive effort instead
     * of an explicit token budget.
     *
     * <p>Only names whose version can actually be read count. An endpoint may serve anything under
     * any name — a relay's own alias, a renamed model, a typo — and sending a parameter the provider
     * does not know is a 400 that is never retried. A name this class cannot read therefore gets no
     * thinking block and no {@code output_config} at all, rather than the newest protocol as a
     * guess.</p>
     */
    public static boolean adaptiveThinking(String modelName) {
        int[] version = claudeVersion(modelName);
        return version != null && compare(version, ADAPTIVE_MAJOR, ADAPTIVE_MINOR) >= 0;
    }

    /**
     * Whether the model accepts the native effort parameter on top of a manual thinking budget.
     *
     * <p>Read from the tier and the generation in the name, not from a list of model ids: a dated
     * snapshot, a renamed tier or a new minor of the same generation reaches the right branch
     * without anyone remembering to extend a list.</p>
     */
    public static boolean supportsNativeEffort(String modelName) {
        int[] version = claudeVersion(modelName);
        if (version == null) return false;
        if (compare(version, ADAPTIVE_MAJOR, ADAPTIVE_MINOR) >= 0) return true;
        return NATIVE_EFFORT_TIER.equals(claudeTier(modelName))
                && compare(version, NATIVE_EFFORT_MAJOR, NATIVE_EFFORT_MINOR) >= 0;
    }

    private static int compare(int[] version, int major, int minor) {
        return version[0] == major ? Integer.compare(version[1], minor) : Integer.compare(version[0], major);
    }

    /**
     * Reads the model version out of a Claude name.
     *
     * @return {@code {major, minor}}, minor 0 when the name carries none, or {@code null} when the
     *         name is not a Claude model version at all
     */
    private static int[] claudeVersion(String modelName) {
        Matcher matched = matchClaudeName(modelName);
        if (matched == null) return null;
        String minor = matched.group(3);
        return new int[]{Integer.parseInt(matched.group(2)), minor == null ? 0 : Integer.parseInt(minor)};
    }

    /** The tier word a Claude name states before its version, for example {@code -opus}. */
    private static String claudeTier(String modelName) {
        Matcher matched = matchClaudeName(modelName);
        return matched == null ? null : matched.group(1);
    }

    private static Matcher matchClaudeName(String modelName) {
        String model = TextUtil.lowercaseOrNull(modelName);
        if (model == null) return null;
        Matcher matched = CLAUDE_VERSION.matcher(model);
        return matched.matches() ? matched : null;
    }

    /**
     * The strength a request finally names: a preset folded for the protocol, a custom strength
     * verbatim.
     *
     * <p>A custom strength is passed through untouched: no preset describes it, so the framework
     * has no rule of its own to apply and must not rewrite a value the caller chose. An unstated
     * effort stays {@code null}.</p>
     */
    public static String intensity(ModelProtocol protocol, String effort) {
        if (effort == null) return null;
        ReasoningEffortPreset preset = ReasoningEffortPreset.of(effort);
        return preset == null ? effort : preset.intensity(protocol);
    }

    /**
     * Preset strengths that are genuinely distinct on this model, weakest first.
     *
     * <p>A protocol that folds nothing gets the full list: the framework cannot know which levels a
     * third-party endpoint accepts, so the UI keeps offering them rather than pretending to know.</p>
     */
    public static List<String> distinct(ModelProtocol protocol) {
        List<String> levels = new ArrayList<>(PRESETS.size());
        for (ReasoningEffortPreset preset : PRESETS) {
            // xhigh and minimal produce exactly the same request as high and low on Anthropic:
            // listing them would promise a difference that does not exist.
            String intensity = preset.intensity(protocol);
            if (!levels.contains(intensity)) levels.add(intensity);
        }
        return List.copyOf(levels);
    }

    /**
     * Thinking budget a manual Anthropic model needs for one preset.
     *
     * @param effort the preset; an unstated one reads as {@code low}
     * @return the budget in tokens
     * @throws IllegalArgumentException for {@code none}, which switches thinking off and therefore
     *                                  spends no budget at all, and for a custom strength, whose
     *                                  budget only the caller could know
     */
    public static int thinkingBudget(String effort) {
        ReasoningEffortPreset preset = effort == null ? ReasoningEffortPreset.LOW : ReasoningEffortPreset.of(effort);
        if (preset == null) {
            throw new IllegalArgumentException(
                    "Reasoning effort '" + effort + "' names no preset and states no thinking budget");
        }
        return switch (preset) {
            case NONE -> throw new IllegalArgumentException(
                    "Reasoning effort 'none' switches thinking off and needs no budget");
            case MINIMAL, LOW -> 1024;
            case MEDIUM -> 4096;
            case HIGH, XHIGH -> 8192;
            case MAX -> 16384;
        };
    }

    /**
     * Why a strength cannot be used with this model and output budget, or {@code null} when it can.
     *
     * <p>A preset is judged by the rules above; a strength that names no preset is a custom strength
     * and reaches the endpoint verbatim, so it is judged only by the shape one value can have and by
     * whether this endpoint takes an effort parameter at all. The rules are what the request gate and
     * the adapter both ask, so a bad pair is refused before the conversation starts and never
     * silently dropped or rewritten on the way out.</p>
     */
    public static String invalidReason(ModelProtocol protocol, String modelName, String effort, Integer maxTokens) {
        if (effort == null) return null;
        String valueRefusal = invalidValueReason(effort);
        if (valueRefusal != null) return valueRefusal;
        ReasoningEffortPreset preset = ReasoningEffortPreset.of(effort);
        if (preset == null) return customRefusal(protocol, modelName, effort);
        if (!isAnthropic(protocol)) return null;
        // "none" switches thinking off, so it spends no budget.
        if (preset == ReasoningEffortPreset.NONE) return null;
        if (!manualThinking(modelName)) return null;
        int outputLimit = maxTokens == null ? DEFAULT_MAX_TOKENS : maxTokens;
        int budget = thinkingBudget(preset.value());
        return budget >= outputLimit
                ? "Thinking budget " + budget + " of level " + preset.value()
                        + " must stay below the output limit " + outputLimit
                : null;
    }

    /**
     * Why a stated strength is not a value a request can carry, or {@code null} when it is.
     *
     * <p>A strength is one token: not blank, no whitespace or control character, and at most
     * {@link #MAX_STRENGTH_LENGTH} characters. Nothing here depends on the model, so a caller that
     * stores a strength before it knows which model will use it asks this same rule instead of
     * carrying a copy of its own.</p>
     */
    public static String invalidValueReason(String effort) {
        if (effort == null) return null;
        if (effort.isBlank()) return "Reasoning effort must state a value: '" + effort + "'";
        if (effort.length() > MAX_STRENGTH_LENGTH) {
            return "Reasoning effort must be at most " + MAX_STRENGTH_LENGTH + " characters: '" + effort + "'";
        }
        for (int index = 0; index < effort.length(); index++) {
            char character = effort.charAt(index);
            if (Character.isWhitespace(character) || Character.isISOControl(character)) {
                return "Reasoning effort must be a single token without whitespace or control characters: '"
                        + effort + "'";
            }
        }
        return null;
    }

    /**
     * Why a custom strength cannot reach this endpoint, or {@code null} when it can.
     *
     * <p>An OpenAI-compatible endpoint takes the strength verbatim, while an Anthropic endpoint has
     * to name it as an effort parameter. A model that derives thinking from a manual budget, or a
     * name the framework cannot classify, has no such parameter to receive it.</p>
     */
    private static String customRefusal(ModelProtocol protocol, String modelName, String effort) {
        if (!isAnthropic(protocol)) return null;
        if (adaptiveThinking(modelName)) return null;
        return "Custom reasoning effort '" + effort + "' is refused on model '" + modelName
                + "': only an adaptive Claude takes an effort parameter, every other Anthropic"
                + " model derives its thinking budget from a preset";
    }

    /** The subset of {@link #PRESETS} that is legal for this model and output budget. */
    public static List<String> usable(ModelProtocol protocol, String modelName, Integer maxTokens) {
        List<String> usable = new ArrayList<>();
        for (String level : distinct(protocol)) {
            if (invalidReason(protocol, modelName, level, maxTokens) == null) usable.add(level);
        }
        return List.copyOf(usable);
    }
}
