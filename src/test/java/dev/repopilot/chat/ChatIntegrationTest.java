package dev.repopilot.chat;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.OAuth2LoginRequestPostProcessor;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import dev.repopilot.IntegrationTest;
import dev.repopilot.TestUsers;
import dev.repopilot.auth.UserRepository;
import dev.repopilot.indexing.Chunk;
import dev.repopilot.indexing.TextLines;
import dev.repopilot.llm.ChatMessage;
import dev.repopilot.llm.NvidiaChatClient;
import dev.repopilot.llm.NvidiaEmbeddingClient;
import dev.repopilot.retrieval.ChunkRepository;
import dev.repopilot.retrieval.HybridRetriever;
import dev.repopilot.retrieval.RetrievedChunk;
import jakarta.servlet.http.Cookie;

@IntegrationTest
class ChatIntegrationTest {

    static final Path FIXTURE = Path.of("src/test/resources/fixture-repo");
    static final String JWT = "src/main/java/com/acme/shop/auth/JwtFilter.java";
    static final String ORDERS = "src/main/java/com/acme/shop/order/OrderService.java";
    static final String SHA = "cafebabecafebabecafebabecafebabecafebabe";

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired UserRepository users;
    @Autowired ChunkRepository chunks;
    @Autowired HybridRetriever retriever;
    @Autowired ClientRegistrationRepository registrations;
    @Autowired ObjectMapper json;
    @MockitoBean NvidiaEmbeddingClient embeddings;
    @MockitoBean NvidiaChatClient chat;

    long userId;
    long repoId;
    OAuth2LoginRequestPostProcessor owner;

    @BeforeEach
    void seed() throws Exception {
        long gh = System.nanoTime();
        userId = users.upsert(gh, "owner" + gh, null);
        owner = TestUsers.login(registrations, userId, gh, "owner" + gh);
        repoId = jdbc.sql("""
                        INSERT INTO repository (user_id, owner, name, status, commit_sha, default_branch)
                        VALUES (?, 'acme', 'shop', 'READY', ?, 'main') RETURNING id""")
                .params(userId, SHA).query(Long.class).single();

        // three chunks with orthogonal unit vectors: e0 = JwtFilter.doFilter, e1 = OrderService.discount, e2 = README
        chunks.insertBatch(repoId, List.of(
                        chunkOf(JWT, 27, 46),
                        chunkOf(ORDERS, 88, 101),
                        chunkOf("README.md", 1, 12)),
                List.of(unit(0), unit(1), unit(2)));
    }

    @Test
    void hybridRetrievalCombinesVectorAndKeywordHits() {
        when(embeddings.embedQuery(anyString())).thenReturn(unit(0)); // semantically closest: JwtFilter

        List<RetrievedChunk> result = retriever.retrieve(repoId, "where is BULK_THRESHOLD applied?");

        // JwtFilter wins the vector ranking, OrderService is the only full-text hit: both are in the top results
        assertThat(result).extracting(RetrievedChunk::path).contains(JWT, ORDERS);
        // OrderService appears in both rankings (vector rank 2 + keyword rank 1), so RRF puts it first
        assertThat(result.getFirst().path()).isEqualTo(ORDERS);
        verify(embeddings).embedQuery("where is BULK_THRESHOLD applied?");
    }

    @Test
    void askStreamsTokensThenValidatedCitationsAndSavesHistory() throws Exception {
        when(embeddings.embedQuery(anyString())).thenReturn(unit(0));
        streamAnswer("The filter returns 401 when the bearer token is missing ",
                "[src/main/java/com/acme/shop/auth/JwtFilter.java:34-37]. ",
                "Valid tokens set the userId attribute [JwtFilter.java:43-44]. ",
                "Billing lives elsewhere [src/main/java/com/acme/shop/billing/Invoice.java:1-9].");

        List<Event> events = ask("How does JwtFilter reject requests without a token?");

        assertThat(events).extracting(Event::name).containsExactly("token", "token", "token", "token", "citations", "done");
        assertThat(events.get(0).data().get("text").asText()).isEqualTo("The filter returns 401 when the bearer token is missing ");

        JsonNode citations = events.get(4).data().get("citations");
        assertThat(citations).hasSize(3);
        assertThat(citations.get(0).get("verified").asBoolean()).isTrue();
        assertThat(citations.get(0).get("url").asText()).isEqualTo(
                "https://github.com/acme/shop/blob/" + SHA + "/" + JWT + "#L34-L37");
        assertThat(citations.get(1).get("verified").asBoolean()).isTrue();
        assertThat(citations.get(1).get("path").asText()).isEqualTo(JWT); // resolved from the file name
        assertThat(citations.get(2).get("verified").asBoolean()).isFalse();
        assertThat(citations.get(2).get("url").isNull()).isTrue();

        // the prompt held line-numbered context from the retrieved chunks
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<ChatMessage>> prompt = ArgumentCaptor.forClass(List.class);
        verify(chat).stream(prompt.capture(), any());
        assertThat(prompt.getValue().getLast().content())
                .contains("] " + JWT + " (lines 27-46)")
                .contains("34 |         if (token.isEmpty()) {")
                .contains("\nQuestion: How does JwtFilter reject requests without a token?\n\n")
                .endsWith(PromptBuilder.REMINDER);

        // history: user + assistant, with citations stored as JSON
        long messageId = events.get(5).data().get("messageId").asLong();
        mvc.perform(get("/api/repos/" + repoId + "/messages").with(owner))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[0].role").value("user"))
                .andExpect(jsonPath("$[0].content").value("How does JwtFilter reject requests without a token?"))
                .andExpect(jsonPath("$[0].citations.length()").value(0))
                .andExpect(jsonPath("$[1].id").value(messageId))
                .andExpect(jsonPath("$[1].role").value("assistant"))
                .andExpect(jsonPath("$[1].content").value(org.hamcrest.Matchers.startsWith("The filter returns 401")))
                .andExpect(jsonPath("$[1].citations.length()").value(3))
                .andExpect(jsonPath("$[1].citations[0].verified").value(true));
    }

    @Test
    void followUpIsRewrittenForRetrievalAndHistoryIsSent() throws Exception {
        when(embeddings.embedQuery(anyString())).thenReturn(unit(1));
        streamAnswer("First answer [README.md:1-3].");
        ask("What does OrderService do?");
        verify(chat, never()).complete(anyList(), anyInt()); // no history yet: no rewrite

        when(chat.complete(anyList(), anyInt())).thenReturn("Where is the OrderService bulk discount applied?");
        streamAnswer("Second answer.");
        ask("and where is it applied?");

        verify(embeddings).embedQuery("Where is the OrderService bulk discount applied?");
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<ChatMessage>> prompt = ArgumentCaptor.forClass(List.class);
        verify(chat, org.mockito.Mockito.times(2)).stream(prompt.capture(), any());
        List<ChatMessage> second = prompt.getAllValues().get(1);
        assertThat(second).extracting(ChatMessage::role).containsExactly("system", "user", "assistant", "user");
        assertThat(second.get(1).content()).isEqualTo("What does OrderService do?");
        assertThat(second.getLast().content()).contains("Question: and where is it applied?\n"); // original wording
    }

    @Test
    void modelErrorBecomesErrorEvent() throws Exception {
        when(embeddings.embedQuery(anyString())).thenReturn(unit(0));
        when(chat.stream(anyList(), any())).thenThrow(new dev.repopilot.llm.NvidiaApiException(429, "NVIDIA API rate limit exceeded"));

        List<Event> events = ask("anything?");

        assertThat(events).extracting(Event::name).containsExactly("error");
        assertThat(events.getFirst().data().get("message").asText()).isEqualTo("NVIDIA API rate limit exceeded");
    }

    @Test
    void userCannotAskOrReadAnotherUsersRepo() throws Exception {
        long strangerGh = System.nanoTime();
        long strangerId = users.upsert(strangerGh, "stranger" + strangerGh, null);
        var stranger = TestUsers.login(registrations, strangerId, strangerGh, "stranger" + strangerGh);

        mvc.perform(csrf(post("/api/repos/" + repoId + "/ask"), stranger)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"question\":\"leak?\"}"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/repos/" + repoId + "/messages").with(stranger)).andExpect(status().isNotFound());
        verify(chat, never()).stream(anyList(), any());
        verify(embeddings, never()).embedQuery(anyString());
    }

    @Test
    void askingBeforeIndexIsReadyIs409() throws Exception {
        jdbc.sql("UPDATE repository SET status = 'EMBEDDING' WHERE id = ?").param(repoId).update();

        mvc.perform(csrf(post("/api/repos/" + repoId + "/ask"), owner)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"question\":\"too early?\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.title").value("Repository not ready"));
    }

    @Test
    void askRequiresCsrfAndAQuestion() throws Exception {
        mvc.perform(post("/api/repos/" + repoId + "/ask").with(owner)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"question\":\"x\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(csrf(post("/api/repos/" + repoId + "/ask"), owner)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"question\":\"  \"}"))
                .andExpect(status().isBadRequest());
    }

    // --- helpers ---

    record Event(String name, JsonNode data) {
    }

    private void streamAnswer(String... tokens) {
        org.mockito.Mockito.doAnswer(inv -> {
            Consumer<String> onToken = inv.getArgument(1);
            for (String t : tokens) {
                onToken.accept(t);
            }
            return String.join("", tokens);
        }).when(chat).stream(anyList(), any());
    }

    private List<Event> ask(String question) throws Exception {
        MvcResult started = mvc.perform(csrf(post("/api/repos/" + repoId + "/ask"), owner)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(java.util.Map.of("question", question))))
                .andExpect(request().asyncStarted())
                .andReturn();
        started.getAsyncResult(10_000);
        mvc.perform(asyncDispatch(started));
        return parseSse(started.getResponse().getContentAsString());
    }

    private List<Event> parseSse(String body) throws Exception {
        List<Event> events = new ArrayList<>();
        for (String block : body.split("\n\n")) {
            String name = null;
            StringBuilder data = new StringBuilder();
            for (String line : block.split("\n")) {
                if (line.startsWith("event:")) {
                    name = line.substring(6).strip();
                } else if (line.startsWith("data:")) {
                    data.append(line.substring(5));
                }
            }
            if (name != null) {
                events.add(new Event(name, json.readTree(data.toString())));
            }
        }
        return events;
    }

    private MockHttpServletRequestBuilder csrf(MockHttpServletRequestBuilder req, OAuth2LoginRequestPostProcessor user)
            throws Exception {
        Cookie xsrf = mvc.perform(get("/api/me").with(user)).andReturn().getResponse().getCookie("XSRF-TOKEN");
        return req.with(user).cookie(xsrf).header("X-XSRF-TOKEN", xsrf.getValue());
    }

    private static Chunk chunkOf(String path, int start, int end) throws Exception {
        List<String> lines = TextLines.split(Files.readString(FIXTURE.resolve(path)));
        return new Chunk(path, path.endsWith(".md") ? "markdown" : "java", start, end,
                String.join("\n", lines.subList(start - 1, end)));
    }

    private static float[] unit(int axis) {
        float[] v = new float[1024];
        v[axis] = 1f;
        return v;
    }
}
