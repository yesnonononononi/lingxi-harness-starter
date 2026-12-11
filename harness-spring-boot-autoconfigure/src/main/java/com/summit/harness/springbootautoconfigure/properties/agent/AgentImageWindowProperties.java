package com.summit.harness.springbootautoconfigure.properties.agent;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * How many images the context may hold, and how many of them one tool round may deliver.
 *
 * <p>Maps to {@code lingxi.agent.runtime.image-window.*}. The two questions are asked separately on
 * purpose: {@code max-images} and {@code retain-images} bound what survives in the context and are
 * spent by the window trimmer, while {@code round-inject-limit} bounds what a single tool round may
 * hand to the model and is spent in call order. Keeping a large history and delivering a few images
 * per round — or the other way round — is a legitimate combination, so the numbers are independent
 * rather than derived from each other.</p>
 *
 * <p>Every component left unconfigured keeps the runtime default: {@code max-images = 15},
 * {@code retain-images = max-images / 2}, {@code round-inject-limit = 7}. Partial configuration
 * therefore never reads as "no images".</p>
 */
@ConfigurationProperties(prefix = "lingxi.agent.runtime.image-window")
public record AgentImageWindowProperties(Integer maxImages, Integer retainImages, Integer roundInjectLimit) {
}
