package dev.repopilot.llm;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientResponseException;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import dev.repopilot.config.NvidiaProperties;

/**
 * Chat completions via {@code POST /chat/completions}. {@link #stream} reads the SSE response
 * ({@code data: {...}} lines ending with {@code data: [DONE]}) and hands each content delta to a callback.
 */
@Component
public class NvidiaChatClient {

    private final NvidiaHttp http;
    private final NvidiaProperties props;
    private final ObjectMapper json;

    public NvidiaChatClient(NvidiaHttp http, ObjectMapper json) {
        this.http = http;
        this.props = http.props();
        this.json = json;
    }

    /**
     * Streams the answer, calling {@code onToken} for each content delta, and returns the full text.
     * Errors before the first token are retried; a failure mid-stream is not (it would repeat tokens).
     */
    public String stream(List<ChatMessage> messages, Consumer<String> onToken) {
        Map<String, Object> body = body(messages, true);
        return http.withRetry("chat", props.chatModel(), () -> http.rest().post()
                .uri("/chat/completions")
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.TEXT_EVENT_STREAM)
                .body(body)
                .exchange((req, res) -> {
                    if (res.getStatusCode().isError()) {
                        byte[] errBody = res.getBody().readNBytes(2000);
                        throw new RestClientResponseException("chat failed", res.getStatusCode(),
                                res.getStatusText(), res.getHeaders(), errBody, StandardCharsets.UTF_8);
                    }
                    StringBuilder full = new StringBuilder();
                    try (var reader = new BufferedReader(new InputStreamReader(res.getBody(), StandardCharsets.UTF_8))) {
                        String line;
                        while ((line = reader.readLine()) != null) {
                            if (!line.startsWith("data:")) {
                                continue; // blank separators, comments, "event:" lines
                            }
                            String data = line.substring(5).strip();
                            if (data.equals("[DONE]")) {
                                break;
                            }
                            String delta = contentDelta(data);
                            if (!delta.isEmpty()) {
                                full.append(delta);
                                onToken.accept(delta);
                            }
                        }
                    } catch (IOException e) {
                        throw new NvidiaApiException(0, "NVIDIA chat stream interrupted", e);
                    }
                    return full.toString();
                }));
    }

    /** Non-streaming completion, used for short helper calls (follow-up question rewriting). */
    public String complete(List<ChatMessage> messages, int maxTokens) {
        Map<String, Object> body = body(messages, false);
        body.put("max_tokens", maxTokens);
        JsonNode res = http.withRetry("chat", props.chatModel(), () -> http.rest().post()
                .uri("/chat/completions")
                .contentType(MediaType.APPLICATION_JSON)
                .body(body)
                .retrieve()
                .body(JsonNode.class));
        return res == null ? "" : res.at("/choices/0/message/content").asText("");
    }

    private Map<String, Object> body(List<ChatMessage> messages, boolean stream) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("model", props.chatModel());
        body.put("messages", messages);
        body.put("temperature", props.temperature());
        body.put("max_tokens", props.maxTokens());
        body.put("stream", stream);
        if (props.disableThinking()) {
            body.put("chat_template_kwargs", Map.of("enable_thinking", false));
        }
        return body;
    }

    private String contentDelta(String data) {
        try {
            JsonNode node = json.readTree(data);
            JsonNode content = node.at("/choices/0/delta/content");
            return content.isTextual() ? content.asText() : ""; // ignores reasoning_content and role-only deltas
        } catch (IOException e) {
            return "";
        }
    }
}
