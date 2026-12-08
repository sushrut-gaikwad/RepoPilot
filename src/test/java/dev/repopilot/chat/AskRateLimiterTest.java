package dev.repopilot.chat;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicLong;

import org.junit.jupiter.api.Test;

class AskRateLimiterTest {

    @Test
    void limitsPerUserPerMinute() {
        AtomicLong now = new AtomicLong(Instant.parse("2026-12-08T10:00:00Z").toEpochMilli());
        Clock clock = new Clock() {
            @Override public ZoneOffset getZone() { return ZoneOffset.UTC; }
            @Override public Clock withZone(java.time.ZoneId zone) { return this; }
            @Override public Instant instant() { return Instant.ofEpochMilli(now.get()); }
        };
        var limiter = new AskRateLimiter(2, clock);

        assertThat(limiter.tryAcquire(1)).isTrue();
        assertThat(limiter.tryAcquire(1)).isTrue();
        assertThat(limiter.tryAcquire(1)).isFalse();
        assertThat(limiter.tryAcquire(2)).isTrue(); // other users unaffected

        now.addAndGet(60_000); // next window
        assertThat(limiter.tryAcquire(1)).isTrue();
    }
}
