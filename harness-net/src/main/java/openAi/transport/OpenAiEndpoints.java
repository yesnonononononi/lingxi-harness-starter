package openAi.transport;

import com.summit.core.conf.ModelConfig;
import com.summit.core.exception.NonRetriableModelException;

import java.net.URI;
import java.util.Objects;

/**
 * Resolves the URL of one operation under an OpenAI-compatible endpoint family.
 *
 * <p>Shared by every modality: the base URL rules (scheme, credentials, fragment, trailing family
 * segment) are properties of the provider, not of what is being generated.</p>
 */
public final class OpenAiEndpoints {

    private OpenAiEndpoints() {
    }

    /**
     * @param config    connection configuration; a missing base URL means the public API
     * @param family    endpoint family under the base path, for example {@code images} or {@code audio}
     * @param operation operation below that family, for example {@code generations} or {@code speech}
     * @param label     provider label used in the failure messages, for example {@code Image}
     * @return absolute endpoint of the operation
     */
    public static URI resolve(ModelConfig config, String family, String operation, String label) {
        URI base;
        try {
            base = URI.create(Objects.requireNonNullElse(config.getBaseUrl(), "https://api.openai.com/v1"));
        } catch (IllegalArgumentException error) {
            throw new NonRetriableModelException("Invalid " + label + " model base URL", null);
        }
        if (!("http".equalsIgnoreCase(base.getScheme()) || "https".equalsIgnoreCase(base.getScheme()))
                || base.getHost() == null || base.getRawUserInfo() != null || base.getRawFragment() != null
                || base.getRawPath().startsWith("//")) {
            throw new NonRetriableModelException(label
                    + " model base URL must be an HTTP(S) endpoint without credentials or a fragment", null);
        }

        String path = withoutFamily(base.getRawPath().replaceFirst("/+$", ""), "/" + family);
        String query = base.getRawQuery();
        return base.resolve(path + "/" + family + "/" + operation + (query == null ? "" : "?" + query));
    }

    /**
     * Drops a base URL that already names the family or one of its operations.
     *
     * <p>{@code https://host/v1}, {@code https://host/v1/audio} and {@code https://host/v1/audio/speech}
     * all have to produce the same endpoint; anything deeper is left alone because it is a path the
     * caller configured deliberately.</p>
     */
    private static String withoutFamily(String path, String familyPath) {
        int index = path.lastIndexOf(familyPath);
        if (index < 0) return path;
        String remainder = path.substring(index + familyPath.length());
        return remainder.isEmpty() || remainder.matches("/[^/]+") ? path.substring(0, index) : path;
    }
}
