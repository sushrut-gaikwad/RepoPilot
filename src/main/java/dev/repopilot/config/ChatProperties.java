package dev.repopilot.config;

import java.time.Duration;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties(prefix = "repopilot.chat")
public record ChatProperties(
        /* Previous question/answer pairs sent with each new question. */
        @DefaultValue("3") int historyTurns,
        /* Rewrite follow-ups ("and where is it called?") into standalone questions before retrieval. */
        @DefaultValue("true") boolean rewriteFollowUps,
        /* Per-user limit on /ask. */
        @DefaultValue("10") int askPerMinute,
        @DefaultValue("3m") Duration streamTimeout) {
}
