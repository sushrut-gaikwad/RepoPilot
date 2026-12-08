package dev.repopilot.llm;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.function.Supplier;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import dev.repopilot.config.NvidiaProperties;

/** Shared RestClient, rate limiter and retry policy for the NVIDIA chat and embedding clients. */
@Component
public class NvidiaHttp {

    private static final Logger log = LoggerFactory.getLogger(NvidiaHttp.class);

    private final RestClient rest;
    private final RateLimiter limiter;
    private final NvidiaProperties props;

    public NvidiaHttp(RestClient.Builder builder, NvidiaProperties props) {
        this.props = props;
        this.limiter = new RateLimiter(props.requestsPerMinute());
        // HTTP/1.1: avoids h2c upgrade problems on plain-HTTP endpoints; SSE streaming works the same
        HttpClient http = HttpClient.newBuilder()
                .version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(Duration.ofSeconds(10))
                .build();
        var factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(props.readTimeout());
        this.rest = builder
                .baseUrl(props.baseUrl())
                .requestFactory(factory)
                .defaultHeaders(h -> {
                    if (props.apiKey() != null && !props.apiKey().isBlank()) {
                        h.setBearerAuth(props.apiKey());
                    }
                    h.set(HttpHeaders.ACCEPT, "application/json");
                })
                .build();
    }

    public RestClient rest() {
        return rest;
    }

    public NvidiaProperties props() {
        return props;
    }

    /**
     * Runs {@code call} under the rate limiter, retrying 429/5xx/network errors with exponential
     * backoff (honouring Retry-After). Other errors fail immediately.
     */
    public <T> T withRetry(String what, String model, Supplier<T> call) {
        for (int attempt = 0; ; attempt++) {
            limiter.acquire();
            try {
                return call.get();
            } catch (RestClientResponseException e) {
                int status = e.getStatusCode().value();
                if (!NvidiaApiException.retryable(status) || attempt >= props.maxRetries()) {
                    String detail = errorDetail(e);
                    log.warn("NVIDIA {} failed: status={} detail={}", what, status, detail);
                    String message = NvidiaApiException.describe(status, model);
                    // validation errors (400/422) explain themselves; the body never contains the key
                    if ((status == 400 || status == 422) && !detail.isEmpty()) {
                        message += ": " + detail;
                    }
                    throw new NvidiaApiException(status, message);
                }
                sleep(what, attempt, status, retryAfter(e));
            } catch (ResourceAccessException e) {
                if (attempt >= props.maxRetries()) {
                    throw new NvidiaApiException(0, "NVIDIA API unreachable: " + e.getMostSpecificCause().getMessage(), e);
                }
                sleep(what, attempt, 0, null);
            }
        }
    }

    private void sleep(String what, int attempt, int status, Duration retryAfter) {
        Duration delay = retryAfter != null ? retryAfter : props.retryBaseDelay().multipliedBy(1L << attempt);
        log.warn("NVIDIA {} failed (status={}), retry {} of {} in {} ms", what, status, attempt + 1,
                props.maxRetries(), delay.toMillis());
        try {
            Thread.sleep(delay.toMillis());
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new NvidiaApiException(0, "Interrupted while retrying NVIDIA " + what, ie);
        }
    }

    /** "detail" (or "message") from a JSON error body, else the start of the body; at most 300 chars. */
    static String errorDetail(RestClientResponseException e) {
        String body = e.getResponseBodyAsString();
        if (body == null || body.isBlank()) {
            return "";
        }
        java.util.regex.Matcher m = java.util.regex.Pattern
                .compile("\"(?:detail|message)\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"").matcher(body);
        String text = m.find() ? m.group(1) : body.strip();
        return text.length() > 300 ? text.substring(0, 300) + "…" : text;
    }

    private static Duration retryAfter(RestClientResponseException e) {
        String header = e.getResponseHeaders() == null ? null : e.getResponseHeaders().getFirst("Retry-After");
        if (header == null) {
            return null;
        }
        try {
            return Duration.ofSeconds(Math.min(Long.parseLong(header.trim()), 60));
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
