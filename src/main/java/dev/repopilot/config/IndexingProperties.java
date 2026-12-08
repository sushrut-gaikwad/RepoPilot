package dev.repopilot.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "repopilot.indexing")
public record IndexingProperties(
        @DefaultValue("512000") long maxFileBytes,
        @DefaultValue("2000") int maxFiles,
        @DefaultValue("60") int windowLines,
        @DefaultValue("10") int overlapLines,
        @DefaultValue("150") int maxAstChunkLines) {
}
