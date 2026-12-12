package com.summit.runtime.model;

import com.summit.core.conf.ModelConfig;

import java.util.List;
import java.util.Map;

/**
 * Every media channel plus the connection configuration each configured media provider owns.
 *
 * <p>One value instead of a constructor parameter per modality: the factory resolves a provider
 * against this table, so the second and third modality cost nothing in its signature.</p>
 */
public record ModelChannels(List<ModelChannel<?>> media, Map<String, ModelConfig> modalityConfigs) {

    public ModelChannels {
        media = media == null ? List.of() : List.copyOf(media);
        modalityConfigs = modalityConfigs == null ? Map.of() : Map.copyOf(modalityConfigs);
    }

    public static ModelChannels empty() {
        return new ModelChannels(List.of(), Map.of());
    }

    /** Connection configuration declared for one media provider, or {@code null} for a chat provider. */
    public ModelConfig configOf(String providerName) {
        return providerName == null ? null : modalityConfigs.get(providerName);
    }
}
