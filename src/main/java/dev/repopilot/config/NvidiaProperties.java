package dev.repopilot.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * NVIDIA API (OpenAI-compatible) settings. The API key is never logged: {@link #toString()} masks it.
 */
@ConfigurationProperties(prefix = "repopilot.nvidia")
public record NvidiaProperties(
        @DefaultValue("https://integrate.api.nvidia.com/v1") String baseUrl,
        String apiKey,
        @DefaultValue("nvidia/nemotron-3.5-lightning-30b-a3b") String chatModel,
        @DefaultValue("nvidia/nemotron-3.5-embed-1b") String embeddingModel,
        @DefaultValue("1024") int embeddingDimensions,
        @DefaultValue("0.1") double temperature,
        @DefaultValue("1024") int maxTokens,
        /* Sends chat_template_kwargs.enable_thinking=false (Nemotron reasoning models). */
        @DefaultValue("true") boolean disableThinking,
        @DefaultValue("32") int embeddingBatchSize,
        @DefaultValue("4") int maxRetries,
        @DefaultValue("1s") Duration retryBaseDelay,
        /* Free tier allows ~40 requests/minute. */
        @DefaultValue("40") int requestsPerMinute,
        @DefaultValue("120s") Duration readTimeout) {

    @Override
    public String toString() {
        return "NvidiaProperties[baseUrl=%s, chatModel=%s, embeddingModel=%s, embeddingDimensions=%d, apiKey=%s]"
                .formatted(baseUrl, chatModel, embeddingModel, embeddingDimensions,
                        apiKey == null || apiKey.isBlank() ? "<unset>" : "***");
    }
}
