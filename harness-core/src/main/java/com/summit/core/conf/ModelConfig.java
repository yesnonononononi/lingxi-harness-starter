package com.summit.core.conf;

import com.summit.core.model.ModelProtocol;
import lombok.Builder;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.Setter;
import lombok.ToString;
import lombok.experimental.SuperBuilder;

import java.time.Duration;

/**
 * What every model selection states, whatever the capability: which protocol, which endpoint, which
 * model name, and how long one call may take.
 *
 * <p>The facts of one capability live on the subclass that serves it — {@link TextModelConfig} for
 * chat and summarization, {@link VisionModelConfig} for image generation and editing,
 * {@link AudioModelConfig} for speech synthesis and transcription. A call site that needs one of them
 * states the subclass in its signature, so a visual or audio selection handed to a chat call is a
 * compile error rather than a field nobody reads.</p>
 *
 * <p>Endpoint fields are optional so a deployment can keep credentials out of its configuration files
 * and let each request carry its own selection. Anything that actually builds a model has to tolerate
 * them being absent; the protocol still has to select a registered implementation.</p>
 */
@Getter
@Setter
@ToString
@EqualsAndHashCode
@SuperBuilder(toBuilder = true)
public abstract class ModelConfig {

    private String baseUrl;
    private String apiKey;
    private String modelName;
    /**
     * Wire protocol of this selection: the single fact that selects an implementation.
     *
     * <p>Stated by whoever builds the configuration, never inferred from the model name — a name is a
     * label the provider chooses, so matching on it routes a correctly configured request to the wrong
     * implementation the day a model is renamed.</p>
     */
    private ModelProtocol protocol;
    private Duration timeout;
    @Builder.Default
    private int maxRetries = 3;

    /**
     * Whether the selected model accepts image input.
     *
     * <p>Nullable on purpose: every configuration written before this field existed must keep
     * working, and a boxed flag read as {@code null} is the only way to tell "unstated" from
     * "declared false". Unstated means supported, because a model that cannot see images rejects the
     * request loudly anyway.</p>
     */
    private Boolean supportsVision;

    /**
     * Whether the gateway may complete this endpoint from the protocol's own path table.
     *
     * <p>{@code baseUrl} is the complete request endpoint by default, so nothing is appended unless
     * the configuration says so: an appended segment silently replaces whatever path a relay serves,
     * and a request that then fails at the wire cannot tell which of the two the caller meant.</p>
     *
     * <p>Set to {@code true} to state a base URL that ends in {@code /v1} and let the gateway add the
     * operation path; a URL that ends differently is refused rather than joined, because guessing
     * where the operation starts is what makes the request reach a path nobody configured. Nullable:
     * unstated means "use the URL verbatim".</p>
     */
    private Boolean appendEndpoint;

    /**
     * Static connection-level HTTP headers sent with every call on this configuration.
     *
     * <p>Frozen with the model configuration revision; per-request or per-session values belong on
     * {@code AgentRequest.requestHeaders} / {@code ModelCommand.requestHeaders()} so dynamic values
     * do not churn configuration snapshots.</p>
     */
    private java.util.Map<String, String> headers = java.util.Map.of();

    public void setHeaders(java.util.Map<String, String> headers) {
        this.headers = ModelHeaders.normalize(headers);
    }

    /** Never {@code null}: an unstated header map reads as empty. */
    public java.util.Map<String, String> headersOrEmpty() {
        return ModelHeaders.normalize(headers);
    }

    public abstract static class ModelConfigBuilder<C extends ModelConfig, B extends ModelConfigBuilder<C, B>> {
        private java.util.Map<String, String> headers = java.util.Map.of();

        public B headers(java.util.Map<String, String> headers) {
            this.headers = ModelHeaders.normalize(headers);
            return self();
        }
    }

    /**
     * Effective vision capability of this selection.
     *
     * <p>The single place the null case is decided; consumers ask here instead of repeating
     * {@code Boolean.FALSE.equals(...)}.</p>
     */
    public boolean visionSupported() {
        return visionSupported(supportsVision);
    }

    /**
     * The unstated-means-supported rule itself, for the callers that carry the raw {@code Boolean}.
     *
     * <p>A runtime context receives the model's capability from the layer that resolved the
     * configuration, so it holds the same nullable flag and must decide the null case the same way.
     * Spelling the rule twice is how the two ends would drift apart the day it changes.</p>
     *
     * @param declared declared capability, {@code null} when the configuration did not say
     * @return whether image input is allowed
     */
    public static boolean visionSupported(Boolean declared) {
        return !Boolean.FALSE.equals(declared);
    }

    /** This configuration read as the text family, for chat and summarization call sites. */
    public TextModelConfig asText() {
        return asFamily(TextModelConfig.class, "text");
    }

    /** This configuration read as the vision family, for image generation and editing call sites. */
    public VisionModelConfig asVision() {
        return asFamily(VisionModelConfig.class, "vision");
    }

    /** This configuration read as the audio family, for speech synthesis and transcription call sites. */
    public AudioModelConfig asAudio() {
        return asFamily(AudioModelConfig.class, "audio");
    }

    /**
     * The single place one configuration family is demanded, so every call site fails the same way.
     *
     * @param family the subclass that serves the family the caller needs
     * @param label  family name used in the failure message
     * @return this configuration, typed
     */
    private <C extends ModelConfig> C asFamily(Class<C> family, String label) {
        if (!family.isInstance(this)) {
            throw new IllegalArgumentException("A " + label + " model configuration is required, but this one is "
                    + getClass().getSimpleName());
        }
        return family.cast(this);
    }
}
