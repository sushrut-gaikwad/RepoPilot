package dev.repopilot.llm;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.core.WireMockConfiguration.wireMockConfig;
import static com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.stream.IntStream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.web.client.RestClient;

import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

import dev.repopilot.config.NvidiaProperties;

class NvidiaEmbeddingClientTest {

    @RegisterExtension
    static WireMockExtension wm = WireMockExtension.newInstance().options(wireMockConfig().dynamicPort()).build();

    /** One 4-dim vector per input: [index, 0, 0, 1]. */
    private static final String TEMPLATE = """
            {"object": "list", "data": [
            {{#each (jsonPath request.body '$.input') as |item|}}
              {"object": "embedding", "index": {{@index}}, "embedding": [{{@index}}.0, 0.0, 0.0, 1.0]}{{#unless @last}},{{/unless}}
            {{/each}}
            ], "model": "m"}""";

    private NvidiaEmbeddingClient client;

    @BeforeEach
    void setUp() {
        client = new NvidiaEmbeddingClient(new NvidiaHttp(RestClient.builder(), props(3)));
    }

    static NvidiaProperties props(int batchSize) {
        return new NvidiaProperties(wm.baseUrl(), "test-key", "chat-m", "embed-m", 4, 0.1, 256, true,
                batchSize, 2, Duration.ofMillis(10), 6000, Duration.ofSeconds(5));
    }

    private static void stubTemplated() {
        wm.stubFor(post("/embeddings").willReturn(aResponse()
                .withHeader("Content-Type", "application/json")
                .withBody(TEMPLATE)
                .withTransformers("response-template")));
    }

    @Test
    void passagesAreBatchedAndSentAsPassage() {
        stubTemplated();
        List<String> inputs = IntStream.range(0, 7).mapToObj(i -> "chunk " + i).toList();

        List<float[]> vectors = client.embedPassages(inputs);

        assertThat(vectors).hasSize(7);
        // batches of 3: [0,1,2] [3,4,5] [6] -> first component is the index within its batch
        assertThat(vectors.stream().map(v -> (int) v[0]).toList()).containsExactly(0, 1, 2, 0, 1, 2, 0);
        wm.verify(3, postRequestedFor(urlEqualTo("/embeddings"))
                .withHeader("Authorization", equalTo("Bearer test-key"))
                .withRequestBody(matchingJsonPath("$.input_type", equalTo("passage")))
                .withRequestBody(matchingJsonPath("$.model", equalTo("embed-m")))
                .withRequestBody(matchingJsonPath("$.encoding_format", equalTo("float")))
                .withRequestBody(matchingJsonPath("$.truncate", equalTo("END")))
                .withRequestBody(matchingJsonPath("$.dimensions", equalTo("4"))));
        wm.verify(postRequestedFor(urlEqualTo("/embeddings"))
                .withRequestBody(equalToJson("{\"input\": [\"chunk 6\"]}", true, true)));
    }

    @Test
    void questionIsSentAsQuery() {
        stubTemplated();

        float[] v = client.embedQuery("where is auth?");

        assertThat(v).containsExactly(0f, 0f, 0f, 1f);
        wm.verify(1, postRequestedFor(urlEqualTo("/embeddings"))
                .withRequestBody(matchingJsonPath("$.input_type", equalTo("query")))
                .withRequestBody(matchingJsonPath("$.input[0]", equalTo("where is auth?"))));
    }

    @Test
    void resultsAreOrderedByIndexNotResponseOrder() {
        wm.stubFor(post("/embeddings").willReturn(okJson("""
                {"data": [{"index": 1, "embedding": [2, 2, 2, 2]}, {"index": 0, "embedding": [1, 1, 1, 1]}]}""")));

        List<float[]> v = client.embedPassages(List.of("a", "b"));

        assertThat(v.get(0)[0]).isEqualTo(1f);
        assertThat(v.get(1)[0]).isEqualTo(2f);
    }

    @Test
    void retriesOn429And5xxThenSucceeds() {
        wm.stubFor(post("/embeddings").inScenario("flaky").whenScenarioStateIs(STARTED)
                .willReturn(aResponse().withStatus(429)).willSetStateTo("second"));
        wm.stubFor(post("/embeddings").inScenario("flaky").whenScenarioStateIs("second")
                .willReturn(aResponse().withStatus(503)).willSetStateTo("ok"));
        wm.stubFor(post("/embeddings").inScenario("flaky").whenScenarioStateIs("ok")
                .willReturn(okJson("{\"data\": [{\"index\": 0, \"embedding\": [1, 2, 3, 4]}]}")));

        assertThat(client.embedQuery("q")).containsExactly(1f, 2f, 3f, 4f);
        wm.verify(3, postRequestedFor(urlEqualTo("/embeddings")));
    }

    @Test
    void givesUpAfterMaxRetries() {
        wm.stubFor(post("/embeddings").willReturn(aResponse().withStatus(500)));

        assertThatThrownBy(() -> client.embedQuery("q"))
                .isInstanceOfSatisfying(NvidiaApiException.class, e -> assertThat(e.status()).isEqualTo(500));
        wm.verify(3, postRequestedFor(urlEqualTo("/embeddings"))); // 1 try + 2 retries
    }

    @Test
    void clientErrorsAreNotRetried() {
        wm.stubFor(post("/embeddings").willReturn(aResponse().withStatus(400).withBody("{\"detail\":\"bad\"}")));

        assertThatThrownBy(() -> client.embedQuery("q"))
                .isInstanceOfSatisfying(NvidiaApiException.class, e -> assertThat(e.status()).isEqualTo(400));
        wm.verify(1, postRequestedFor(urlEqualTo("/embeddings")));
    }

    @Test
    void unavailableModelHasHelpfulMessageWithoutKey() {
        wm.stubFor(post("/embeddings").willReturn(aResponse().withStatus(410)));

        assertThatThrownBy(() -> client.embedQuery("q"))
                .hasMessageContaining("embed-m")
                .hasMessageContaining("/v1/models")
                .hasMessageNotContaining("test-key");
    }

    @Test
    void wrongDimensionCountFails() {
        wm.stubFor(post("/embeddings").willReturn(okJson("{\"data\": [{\"index\": 0, \"embedding\": [1, 2]}]}")));

        assertThatThrownBy(() -> client.embedQuery("q")).hasMessageContaining("expected 4");
    }

    @Test
    void rateLimiterSpacesCalls() {
        RateLimiter limiter = new RateLimiter(600); // one per 100 ms
        long start = System.nanoTime();
        for (int i = 0; i < 4; i++) {
            limiter.acquire();
        }
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isGreaterThanOrEqualTo(Duration.ofMillis(290));
    }
}
