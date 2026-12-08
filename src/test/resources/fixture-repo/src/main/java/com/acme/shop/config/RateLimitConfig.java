package com.acme.shop.config;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Fixed-window rate limiting per client IP. The limit comes from {@code RATE_LIMIT_PER_MINUTE}
 * (default 120); requests over the limit get HTTP 429.
 */
public class RateLimitConfig {

    private final int limitPerMinute;
    private final Map<String, Window> windows = new ConcurrentHashMap<>();

    public RateLimitConfig(Map<String, String> env) {
        this.limitPerMinute = Integer.parseInt(env.getOrDefault("RATE_LIMIT_PER_MINUTE", "120"));
    }

    /** True if the client may proceed; counts the request against the current one-minute window. */
    public boolean tryAcquire(String clientIp, long nowMillis) {
        long windowStart = nowMillis - (nowMillis % Duration.ofMinutes(1).toMillis());
        Window w = windows.compute(clientIp, (ip, old) ->
                old == null || old.start != windowStart ? new Window(windowStart, 1) : new Window(windowStart, old.count + 1));
        return w.count <= limitPerMinute;
    }

    private record Window(long start, int count) {
    }
}
