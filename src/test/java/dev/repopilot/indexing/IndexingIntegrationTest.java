package dev.repopilot.indexing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.security.oauth2.client.registration.ClientRegistrationRepository;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.OAuth2LoginRequestPostProcessor;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import dev.repopilot.IntegrationTest;
import dev.repopilot.TestUsers;
import dev.repopilot.auth.UserRepository;
import dev.repopilot.github.GitHubClient;
import dev.repopilot.github.GitHubException;
import dev.repopilot.github.GitHubRepo;
import dev.repopilot.github.TarballExtractor;
import dev.repopilot.llm.NvidiaEmbeddingClient;
import jakarta.servlet.http.Cookie;

/** Indexes src/test/resources/fixture-repo end to end with GitHub and NVIDIA stubbed. */
@IntegrationTest
class IndexingIntegrationTest {

    static final Path FIXTURE = Path.of("src/test/resources/fixture-repo");
    static final String SHA1 = "1111111111111111111111111111111111111111";
    static final String SHA2 = "2222222222222222222222222222222222222222";
    static final int DIMS = 1024;

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired UserRepository users;
    @Autowired ClientRegistrationRepository registrations;
    @Autowired ObjectMapper json;
    @MockitoBean GitHubClient github;
    @MockitoBean NvidiaEmbeddingClient embeddings;

    final List<String> embeddedTexts = Collections.synchronizedList(new ArrayList<>());

    @BeforeEach
    void stubs() throws IOException {
        // GitHub resolves owner/name case-insensitively and returns the canonical spelling
        when(github.getRepo(anyString(), argThat("acme"::equalsIgnoreCase), argThat("shop"::equalsIgnoreCase))).thenReturn(new GitHubRepo(
                1, "shop", "acme/shop", new GitHubRepo.Owner("acme"), true, null, "Java", "main", Instant.now()));
        when(github.headSha(anyString(), eq("acme"), eq("shop"), eq("main"))).thenReturn(SHA1);
        doAnswer(inv -> extractFixture(inv.getArgument(4)))
                .when(github).downloadAndExtract(anyString(), eq("acme"), eq("shop"), anyString(), any());
        when(embeddings.batchSize()).thenReturn(8);
        when(embeddings.embedPassages(anyList())).thenAnswer(inv -> {
            List<String> texts = inv.getArgument(0);
            embeddedTexts.addAll(texts);
            return texts.stream().map(IndexingIntegrationTest::fakeVector).toList();
        });
    }

    @Test
    void indexesFixtureRepoEndToEnd() throws Exception {
        long userId = users.upsert(3001, "dana", null);
        var dana = TestUsers.login(registrations, userId, 3001, "dana");

        JsonNode queued = body(mvc.perform(withCsrf(post("/api/repos"), dana)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"owner\":\"acme\",\"name\":\"shop\"}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.fullName").value("acme/shop"))
                .andExpect(jsonPath("$.commitSha").value(SHA1)));
        long id = queued.get("id").asLong();

        JsonNode ready = awaitStatus(id, dana, "READY");
        assertThat(ready.get("progress").asInt()).isEqualTo(100);
        // 11 fixture files + data.bin.txt, which passes the path rules but is dropped on read (NUL bytes)
        assertThat(ready.get("filesTotal").asInt()).isEqualTo(12);
        assertThat(ready.get("filesProcessed").asInt()).isEqualTo(12);
        int chunkCount = ready.get("chunksTotal").asInt();
        assertThat(chunkCount).isPositive().isEqualTo(ready.get("chunksEmbedded").asInt());
        assertThat(ready.get("indexedAt").isNull()).isFalse();

        // filtered files never reach the index
        List<String> paths = jdbc.sql("SELECT DISTINCT path FROM code_chunk WHERE repository_id = ?")
                .param(id).query(String.class).list();
        assertThat(paths).containsExactlyInAnyOrder(
                "README.md",
                "docs/deployment.md",
                "scripts/cleanup_carts.py",
                "scripts/sales_report.py",
                "src/main/java/com/acme/shop/auth/JwtFilter.java",
                "src/main/java/com/acme/shop/auth/TokenService.java",
                "src/main/java/com/acme/shop/config/RateLimitConfig.java",
                "src/main/java/com/acme/shop/inventory/InventoryRepository.java",
                "src/main/java/com/acme/shop/notify/EmailSender.java",
                "src/main/java/com/acme/shop/order/Order.java",
                "src/main/java/com/acme/shop/order/OrderService.java");

        // every stored chunk's content is exactly its line range in the source file
        List<Map<String, Object>> rows = jdbc.sql("""
                        SELECT path, language, start_line, end_line, content, vector_dims(embedding) AS dims,
                               content_tsv IS NOT NULL AS has_tsv
                        FROM code_chunk WHERE repository_id = ?""")
                .param(id).query().listOfRows();
        assertThat(rows).hasSize(chunkCount);
        for (Map<String, Object> r : rows) {
            List<String> lines = TextLines.split(Files.readString(FIXTURE.resolve((String) r.get("path"))));
            int s = (Integer) r.get("start_line");
            int e = (Integer) r.get("end_line");
            assertThat(s).isBetween(1, e);
            assertThat(e).isLessThanOrEqualTo(lines.size());
            assertThat(r.get("content")).isEqualTo(String.join("\n", lines.subList(s - 1, e)));
            assertThat(r.get("dims")).isEqualTo(DIMS);
            assertThat(r.get("has_tsv")).isEqualTo(true);
        }
        assertThat(rows).anySatisfy(r -> assertThat(r.get("language")).isEqualTo("python"));
        assertThat(rows).anySatisfy(r -> assertThat(r.get("language")).isEqualTo("markdown"));

        // OrderService (~120 lines) is split by the AST chunker, not kept whole
        assertThat(rows.stream().filter(r -> r.get("path").toString().endsWith("OrderService.java")).count())
                .isGreaterThan(1);

        // full-text index works on identifiers
        Long tsvHits = jdbc.sql("""
                        SELECT count(*) FROM code_chunk
                        WHERE repository_id = ? AND content_tsv @@ websearch_to_tsquery('simple', 'BULK_THRESHOLD')""")
                .param(id).query(Long.class).single();
        assertThat(tsvHits).isPositive();

        // chunks were embedded as passages, with the File/Language/Lines header
        verify(embeddings, never()).embedQuery(anyString());
        assertThat(embeddedTexts).hasSize(chunkCount).allSatisfy(t -> assertThat(t).startsWith("File: "));
        assertThat(embeddedTexts).anySatisfy(t -> assertThat(t)
                .startsWith("File: src/main/java/com/acme/shop/auth/JwtFilter.java\nLanguage: java\nLines: "));

        // same SHA: no re-index
        mvc.perform(withCsrf(post("/api/repos"), dana)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"owner\":\"acme\",\"name\":\"shop\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("READY"));
        verify(github, times(1)).downloadAndExtract(anyString(), anyString(), anyString(), anyString(), any());

        // new SHA: re-index replaces the old chunks
        when(github.headSha(anyString(), eq("acme"), eq("shop"), eq("main"))).thenReturn(SHA2);
        mvc.perform(withCsrf(post("/api/repos"), dana)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"owner\":\"ACME\",\"name\":\"Shop\"}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.id").value(id));
        JsonNode reindexed = awaitStatus(id, dana, "READY");
        assertThat(reindexed.get("commitSha").asText()).isEqualTo(SHA2);
        assertThat(countChunks(id)).isEqualTo(chunkCount);

        // list shows the repo
        mvc.perform(get("/api/repos").with(dana))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].id").value(id));

        // delete removes the chunks
        mvc.perform(withCsrf(delete("/api/repos/" + id), dana)).andExpect(status().isNoContent());
        assertThat(countChunks(id)).isZero();
        mvc.perform(get("/api/repos/" + id).with(dana)).andExpect(status().isNotFound());
    }

    @Test
    void otherUsersGet404ForSomeoneElsesRepo() throws Exception {
        long ownerId = users.upsert(3002, "erin", null);
        long strangerId = users.upsert(3003, "frank", null);
        long repoId = jdbc.sql("INSERT INTO repository (user_id, owner, name, status) VALUES (?, 'acme', 'secret', 'READY') RETURNING id")
                .param(ownerId).query(Long.class).single();
        var frank = TestUsers.login(registrations, strangerId, 3003, "frank");

        mvc.perform(get("/api/repos/" + repoId).with(frank))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));
        mvc.perform(withCsrf(delete("/api/repos/" + repoId), frank)).andExpect(status().isNotFound());
        mvc.perform(get("/api/repos").with(frank)).andExpect(jsonPath("$.length()").value(0));
        assertThat(jdbc.sql("SELECT count(*) FROM repository WHERE id = ?").param(repoId).query(Long.class).single())
                .isEqualTo(1L);
    }

    @Test
    void downloadFailureMarksRepoFailed() throws Exception {
        long userId = users.upsert(3004, "gina", null);
        var gina = TestUsers.login(registrations, userId, 3004, "gina");
        doThrow(new GitHubException(404, "Repository or ref not found on GitHub"))
                .when(github).downloadAndExtract(anyString(), anyString(), anyString(), anyString(), any());

        long id = body(mvc.perform(withCsrf(post("/api/repos"), gina)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"owner\":\"acme\",\"name\":\"shop\"}"))
                .andExpect(status().isAccepted())).get("id").asLong();

        JsonNode failed = awaitStatus(id, gina, "FAILED");
        assertThat(failed.get("error").asText()).isEqualTo("Repository or ref not found on GitHub");
    }

    /** NVIDIA rejects a whole batch (422) when one input fails content screening: only that chunk is skipped. */
    @Test
    void chunkRejectedByEmbeddingApiIsSkippedNotFatal() throws Exception {
        long userId = users.upsert(3006, "ivan", null);
        var ivan = TestUsers.login(registrations, userId, 3006, "ivan");
        when(embeddings.embedPassages(anyList())).thenAnswer(inv -> {
            List<String> texts = inv.getArgument(0);
            if (texts.stream().anyMatch(t -> t.startsWith("File: src/main/java/com/acme/shop/auth/JwtFilter.java"))) {
                throw new dev.repopilot.llm.NvidiaApiException(422, "input rejected by content safety screening");
            }
            return texts.stream().map(IndexingIntegrationTest::fakeVector).toList();
        });

        long id = body(mvc.perform(withCsrf(post("/api/repos"), ivan)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"owner\":\"acme\",\"name\":\"shop\"}"))
                .andExpect(status().isAccepted())).get("id").asLong();

        JsonNode ready = awaitStatus(id, ivan, "READY");
        List<String> paths = jdbc.sql("SELECT DISTINCT path FROM code_chunk WHERE repository_id = ?")
                .param(id).query(String.class).list();
        assertThat(paths).hasSize(10).doesNotContain("src/main/java/com/acme/shop/auth/JwtFilter.java");
        assertThat(countChunks(id)).isEqualTo(ready.get("chunksTotal").asInt() - 1);
    }

    @Test
    void invalidRepoNameIsRejected() throws Exception {
        long userId = users.upsert(3005, "hank", null);
        var hank = TestUsers.login(registrations, userId, 3005, "hank");

        mvc.perform(withCsrf(post("/api/repos"), hank)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"owner\":\"../etc\",\"name\":\"x\"}"))
                .andExpect(status().isBadRequest());
    }

    // --- helpers ---

    /** Copies the fixture and adds files the filter must drop. */
    static TarballExtractor.Result extractFixture(Path target) throws IOException {
        try (Stream<Path> files = Files.walk(FIXTURE)) {
            for (Path src : files.filter(Files::isRegularFile).toList()) {
                Path dest = target.resolve(FIXTURE.relativize(src).toString());
                Files.createDirectories(dest.getParent());
                Files.copy(src, dest);
            }
        }
        write(target, "node_modules/left-pad/index.js", "module.exports = function () {};");
        write(target, "package-lock.json", "{\"lockfileVersion\": 3}");
        write(target, "web/app.min.js", "var a=1;");
        write(target, "build/generated/Out.java", "class Out {}");
        Files.write(target.resolve("docs/logo.png"), new byte[] {(byte) 0x89, 'P', 'N', 'G', 0, 0});
        Files.write(target.resolve("data.bin.txt"), new byte[] {'a', 0, 'b'});
        return new TarballExtractor.Result(target, 0, 0, 0);
    }

    private static void write(Path root, String rel, String content) throws IOException {
        Path p = root.resolve(rel);
        Files.createDirectories(p.getParent());
        Files.writeString(p, content, StandardCharsets.UTF_8);
    }

    static float[] fakeVector(String text) {
        float[] v = new float[DIMS];
        int h = text.hashCode();
        for (int i = 0; i < DIMS; i++) {
            h = h * 31 + i;
            v[i] = (h % 1000) / 1000f;
        }
        return v;
    }

    private MockHttpServletRequestBuilder withCsrf(MockHttpServletRequestBuilder req, OAuth2LoginRequestPostProcessor user)
            throws Exception {
        Cookie xsrf = mvc.perform(get("/api/me").with(user)).andReturn().getResponse().getCookie("XSRF-TOKEN");
        return req.with(user).cookie(xsrf).header("X-XSRF-TOKEN", xsrf.getValue());
    }

    private JsonNode awaitStatus(long id, OAuth2LoginRequestPostProcessor user, String expected) {
        JsonNode[] last = new JsonNode[1];
        await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(100)).until(() -> {
            last[0] = body(mvc.perform(get("/api/repos/" + id).with(user)).andExpect(status().isOk()));
            String s = last[0].get("status").asText();
            if (!s.equals(expected) && (s.equals("READY") || s.equals("FAILED"))) {
                throw new AssertionError("Ended in " + s + ": " + last[0]);
            }
            return s.equals(expected);
        });
        return last[0];
    }

    private JsonNode body(org.springframework.test.web.servlet.ResultActions result) throws Exception {
        return json.readTree(result.andReturn().getResponse().getContentAsString());
    }

    private int countChunks(long repoId) {
        return jdbc.sql("SELECT count(*) FROM code_chunk WHERE repository_id = ?").param(repoId)
                .query(Integer.class).single();
    }
}
