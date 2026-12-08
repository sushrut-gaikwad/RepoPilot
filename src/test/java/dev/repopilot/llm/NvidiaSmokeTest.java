package dev.repopilot.llm;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * Hits the real NVIDIA API. Disabled by default; run manually with
 * {@code ./mvnw test -Dtest=NvidiaSmokeTest "-Djunit.jupiter.conditions.deactivate=org.junit.*DisabledCondition"}
 * after putting NVIDIA_API_KEY in .env.
 * Never prints the key.
 */
@Disabled("Calls the real NVIDIA API; run manually")
class NvidiaSmokeTest {

    private static final String BASE = env("NVIDIA_BASE_URL").orElse("https://integrate.api.nvidia.com/v1");
    private static final String CHAT_MODEL = env("NVIDIA_CHAT_MODEL").orElse("nvidia/nemotron-3.5-lightning-30b-a3b");
    private static final String EMBED_MODEL = env("NVIDIA_EMBEDDING_MODEL").orElse("nvidia/nemotron-3.5-embed-1b");
    private static final int DIMS = Integer.parseInt(env("NVIDIA_EMBEDDING_DIMENSIONS").orElse("1024"));

    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(15)).build();
    private final ObjectMapper json = new ObjectMapper();

    /** Our real clients (streaming chat + embeddings) against the live API. */
    @Test
    void appClientsStreamAndEmbed() {
        var props = new dev.repopilot.config.NvidiaProperties(BASE, env("NVIDIA_API_KEY").orElseThrow(), CHAT_MODEL,
                EMBED_MODEL, DIMS, 0.1, 128, true, 32, 2, Duration.ofSeconds(1), 40, Duration.ofSeconds(60));
        var nvidia = new NvidiaHttp(org.springframework.web.client.RestClient.builder(), props);
        var chat = new NvidiaChatClient(nvidia, json);
        var tokens = new java.util.ArrayList<String>();

        long start = System.nanoTime();
        String answer = chat.stream(List.of(
                ChatMessage.system("Answer in one short sentence and cite like [A.java:1-2]."),
                ChatMessage.user("Context:\n[1] A.java (lines 1-2)\n1 | int add(int a, int b) {\n2 |   return a + b; }\n\n"
                        + "Question: what does add return?")), tokens::add);
        System.out.println("[smoke] streamed " + tokens.size() + " deltas in "
                + (System.nanoTime() - start) / 1_000_000 + " ms: " + answer.strip());
        assertThat(tokens.size()).isGreaterThan(1);
        assertThat(String.join("", tokens)).isEqualTo(answer);

        var embed = new NvidiaEmbeddingClient(nvidia);
        assertThat(embed.embedPassages(List.of("a", "b", "c"))).hasSize(3).allSatisfy(v -> assertThat(v).hasSize(DIMS));
        assertThat(embed.embedQuery("what does add return?")).hasSize(DIMS);
    }

    @Test
    void chatCompletion() throws Exception {
        var body = Map.of(
                "model", CHAT_MODEL,
                "temperature", 0.1,
                "max_tokens", 32,
                // Nemotron 3.5 is a reasoning model; answers stream faster with thinking off
                "chat_template_kwargs", Map.of("enable_thinking", false),
                "messages", List.of(Map.of("role", "user", "content", "Reply with exactly: pong")));
        JsonNode res = post("/chat/completions", body);
        String text = res.at("/choices/0/message/content").asText();
        System.out.println("[smoke] chat model=" + CHAT_MODEL + " reply=" + text.strip());
        assertThat(text).isNotBlank();
    }

    @Test
    void embeddingsPassageAndQuery() throws Exception {
        for (String inputType : List.of("passage", "query")) {
            var body = new java.util.LinkedHashMap<String, Object>();
            body.put("model", EMBED_MODEL);
            body.put("input", List.of("public class JwtFilter extends OncePerRequestFilter {}"));
            body.put("input_type", inputType);
            body.put("encoding_format", "float");
            body.put("truncate", "END");
            body.put("dimensions", DIMS); // matryoshka model: request the size the schema expects
            JsonNode res = post("/embeddings", body);
            int size = res.at("/data/0/embedding").size();
            System.out.println("[smoke] embeddings model=" + EMBED_MODEL + " input_type=" + inputType + " dims=" + size);
            assertThat(size).isEqualTo(DIMS);
        }
    }

    private JsonNode post(String path, Object body) throws IOException, InterruptedException {
        String key = env("NVIDIA_API_KEY").filter(k -> !k.isBlank())
                .orElseThrow(() -> new IllegalStateException("NVIDIA_API_KEY not set (env or .env)"));
        var req = HttpRequest.newBuilder(URI.create(BASE + path))
                .timeout(Duration.ofSeconds(60))
                .header("Authorization", "Bearer " + key)
                .header("Content-Type", "application/json")
                .header("Accept", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body)))
                .build();
        var res = http.send(req, HttpResponse.BodyHandlers.ofString());
        if (res.statusCode() != 200) {
            throw new AssertionError("POST " + path + " -> HTTP " + res.statusCode() + ": "
                    + res.body().substring(0, Math.min(500, res.body().length()))
                    + "\nCheck GET " + BASE + "/models for available models.");
        }
        return json.readTree(res.body());
    }

    /** Reads a variable from the environment, falling back to ./.env. */
    private static Optional<String> env(String name) {
        String v = System.getenv(name);
        if (v != null && !v.isBlank()) {
            return Optional.of(v);
        }
        Path dotenv = Path.of(".env");
        if (!Files.exists(dotenv)) {
            return Optional.empty();
        }
        try {
            return Files.readAllLines(dotenv).stream()
                    .map(String::strip)
                    .filter(l -> l.startsWith(name + "="))
                    .map(l -> l.substring(name.length() + 1).strip())
                    .filter(s -> !s.isEmpty())
                    .findFirst();
        } catch (IOException e) {
            return Optional.empty();
        }
    }
}
