package dev.repopilot.llm;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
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
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.web.client.RestClient;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.junit5.WireMockExtension;

import dev.repopilot.config.NvidiaProperties;

class NvidiaChatClientTest {

    @RegisterExtension
    static WireMockExtension wm = WireMockExtension.newInstance().options(wireMockConfig().dynamicPort()).build();

    static final String SSE = """
            data: {"id":"1","choices":[{"index":0,"delta":{"role":"assistant","content":""}}]}

            data: {"id":"1","choices":[{"index":0,"delta":{"reasoning_content":"thinking..."}}]}

            data: {"id":"1","choices":[{"index":0,"delta":{"content":"The filter "}}]}

            : keep-alive comment

            data: {"id":"1","choices":[{"index":0,"delta":{"content":"checks tokens [A.java:1-2]."}}]}

            data: {"id":"1","choices":[{"index":0,"delta":{},"finish_reason":"stop"}]}

            data: [DONE]

            data: {"id":"1","choices":[{"index":0,"delta":{"content":"after done, ignored"}}]}

            """;

    private NvidiaChatClient client;

    @BeforeEach
    void setUp() {
        var props = new NvidiaProperties(wm.baseUrl(), "test-key", "chat-m", "embed-m", 4, 0.1, 256, true,
                3, 2, Duration.ofMillis(10), 6000, Duration.ofSeconds(5));
        client = new NvidiaChatClient(new NvidiaHttp(RestClient.builder(), props), new ObjectMapper());
    }

    @Test
    void streamsContentDeltasAndStopsAtDone() {
        wm.stubFor(post("/chat/completions").willReturn(aResponse()
                .withHeader("Content-Type", "text/event-stream").withBody(SSE)));
        List<String> tokens = new ArrayList<>();

        String full = client.stream(List.of(ChatMessage.system("sys"), ChatMessage.user("q")), tokens::add);

        assertThat(tokens).containsExactly("The filter ", "checks tokens [A.java:1-2].");
        assertThat(full).isEqualTo("The filter checks tokens [A.java:1-2].");
        wm.verify(postRequestedFor(urlEqualTo("/chat/completions"))
                .withHeader("Authorization", equalTo("Bearer test-key"))
                .withHeader("Accept", equalTo("text/event-stream"))
                .withRequestBody(matchingJsonPath("$.model", equalTo("chat-m")))
                .withRequestBody(matchingJsonPath("$.stream", equalTo("true")))
                .withRequestBody(matchingJsonPath("$.temperature", equalTo("0.1")))
                .withRequestBody(matchingJsonPath("$.chat_template_kwargs.enable_thinking", equalTo("false")))
                .withRequestBody(matchingJsonPath("$.messages[0].role", equalTo("system")))
                .withRequestBody(matchingJsonPath("$.messages[1].content", equalTo("q"))));
    }

    @Test
    void retriesRateLimitBeforeStreamStarts() {
        wm.stubFor(post("/chat/completions").inScenario("s").whenScenarioStateIs(STARTED)
                .willReturn(aResponse().withStatus(429).withHeader("Retry-After", "0")).willSetStateTo("ok"));
        wm.stubFor(post("/chat/completions").inScenario("s").whenScenarioStateIs("ok")
                .willReturn(aResponse().withHeader("Content-Type", "text/event-stream").withBody(SSE)));

        assertThat(client.stream(List.of(ChatMessage.user("q")), t -> { })).startsWith("The filter");
        wm.verify(2, postRequestedFor(urlEqualTo("/chat/completions")));
    }

    @Test
    void unavailableModelFailsWithHelpfulMessage() {
        wm.stubFor(post("/chat/completions").willReturn(aResponse().withStatus(404)));

        assertThatThrownBy(() -> client.stream(List.of(ChatMessage.user("q")), t -> { }))
                .isInstanceOfSatisfying(NvidiaApiException.class, e -> assertThat(e.status()).isEqualTo(404))
                .hasMessageContaining("chat-m").hasMessageContaining("/v1/models");
    }

    @Test
    void completeReturnsMessageContent() {
        wm.stubFor(post("/chat/completions").willReturn(okJson("""
                {"choices":[{"index":0,"message":{"role":"assistant","content":"Where is JwtFilter used?"}}]}""")));

        assertThat(client.complete(List.of(ChatMessage.user("q")), 50)).isEqualTo("Where is JwtFilter used?");
        wm.verify(postRequestedFor(urlEqualTo("/chat/completions"))
                .withRequestBody(matchingJsonPath("$.stream", equalTo("false")))
                .withRequestBody(matchingJsonPath("$.max_tokens", equalTo("50"))));
    }
}
