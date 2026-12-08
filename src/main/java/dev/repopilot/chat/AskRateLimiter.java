package dev.repopilot.chat;

import java.time.Clock;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import dev.repopilot.config.ChatProperties;

/** Fixed one-minute window per user, in memory (single instance). Protects the shared NVIDIA quota. */
@Component
public class AskRateLimiter {

    private record Window(long minute, int count) {
    }

    private final int perMinute;
    private final Clock clock;
    private final Map<Long, Window> windows = new ConcurrentHashMap<>();

    @Autowired
    public AskRateLimiter(ChatProperties props) {
        this(props.askPerMinute(), Clock.systemUTC());
    }

    AskRateLimiter(int perMinute, Clock clock) {
        this.perMinute = perMinute;
        this.clock = clock;
    }

    public boolean tryAcquire(long userId) {
        long minute = clock.millis() / 60_000;
        Window w = windows.compute(userId, (id, old) ->
                old == null || old.minute() != minute ? new Window(minute, 1) : new Window(minute, old.count() + 1));
        return w.count() <= perMinute;
    }
}
