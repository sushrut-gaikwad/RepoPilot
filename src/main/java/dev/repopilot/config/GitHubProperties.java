package dev.repopilot.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "repopilot.github")
public record GitHubProperties(
        @DefaultValue("https://api.github.com") String apiBaseUrl,
        @DefaultValue("10s") Duration connectTimeout,
        @DefaultValue("120s") Duration readTimeout,
        /* Upper bound on bytes written while extracting one tarball. */
        @DefaultValue("524288000") long maxExtractedBytes,
        /* Pages of 100 repos fetched from /user/repos. */
        @DefaultValue("3") int maxRepoPages) {
}
