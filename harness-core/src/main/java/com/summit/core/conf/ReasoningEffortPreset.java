package com.summit.core.conf;

import com.summit.core.model.ModelProtocol;

/**
 * The thinking levels a request may name by preset, weakest first.
 *
 * <p>A preset names a thinking strength; it is not the admission list of the request layer. An
 * endpoint may take strengths no preset names, and a caller states one of those as a raw string that
 * reaches the wire verbatim (see {@link ReasoningEffortPlan}). What stays fixed here is the
 * vocabulary the framework itself gives semantics to: the folding an Anthropic endpoint needs and
 * the thinking budget of a manual Anthropic model.</p>
 */
public enum ReasoningEffortPreset {

    /** Switches thinking off and spends no thinking budget. */
    NONE("none"),
    MINIMAL("minimal"),
    LOW("low"),
    MEDIUM("medium"),
    HIGH("high"),
    XHIGH("xhigh"),
    MAX("max");

    private final String value;

    ReasoningEffortPreset(String value) {
        this.value = value;
    }

    /** The strength literal this preset names. */
    public String value() {
        return value;
    }

    /**
     * The strength this preset asks for on the given protocol.
     *
     * <p>Anthropic folds {@code xhigh} into {@code high} and {@code minimal} into {@code low},
     * because those pairs build the very same request there. Any other protocol — an unstated one
     * included — takes the literal verbatim.</p>
     */
    public String intensity(ModelProtocol protocol) {
        if (protocol != ModelProtocol.ANTHROPIC) return value;
        return switch (this) {
            case XHIGH -> HIGH.value;
            case MINIMAL -> LOW.value;
            default -> value;
        };
    }

    /**
     * The preset a stated strength names, ignoring case.
     *
     * @param strength the stated strength; may be {@code null}
     * @return the preset, or {@code null} when the strength names none and is therefore a custom
     *         strength
     */
    public static ReasoningEffortPreset of(String strength) {
        if (strength == null) return null;
        for (ReasoningEffortPreset preset : values()) {
            if (preset.value.equalsIgnoreCase(strength)) return preset;
        }
        return null;
    }
}
