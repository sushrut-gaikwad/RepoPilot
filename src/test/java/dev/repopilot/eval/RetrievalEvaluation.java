package dev.repopilot.eval;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Stream;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;

import dev.repopilot.TestcontainersConfiguration;
import dev.repopilot.auth.UserRepository;
import dev.repopilot.chat.CitationParser;
import dev.repopilot.chat.CitationValidator;
import dev.repopilot.chat.PromptBuilder;
import dev.repopilot.config.NvidiaProperties;
import dev.repopilot.github.GitHubClient;
import dev.repopilot.github.GitHubRepo;
import dev.repopilot.github.TarballExtractor;
import dev.repopilot.indexing.IndexingService;
import dev.repopilot.llm.NvidiaChatClient;
import dev.repopilot.llm.NvidiaEmbeddingClient;
import dev.repopilot.repo.Repo;
import dev.repopilot.repo.RepoRepository;
import dev.repopilot.repo.RepoStatus;
import dev.repopilot.retrieval.ChunkRepository;
import dev.repopilot.retrieval.HybridRetriever;
import dev.repopilot.retrieval.KeywordQuery;
import dev.repopilot.retrieval.RetrievedChunk;

/**
 * Offline evaluation against the REAL NVIDIA API (embeddings + chat), Postgres in Testcontainers.
 * GitHub is stubbed by copying the dataset's source files. Writes eval/results.md and eval/results.json.
 *
 * <p>Run: {@code ./mvnw test -Dtest=RetrievalEvaluation -Deval=true -Dskip.frontend=true}
 * (needs NVIDIA_API_KEY in .env or the environment).
 *
 * <p>Metrics per dataset:
 * <ul>
 *   <li>hit-rate@8: share of questions where an expected file is among the top 8 chunks, reported for
 *       vector-only, keyword-only and hybrid (RRF) retrieval;</li>
 *   <li>MRR@8 (hybrid): mean of 1/rank of the first chunk from an expected file;</li>
 *   <li>citation validity: verified citations / all citations in generated answers;</li>
 *   <li>grounded answers: answers with at least one verified citation into an expected file.</li>
 * </ul>
 */
@EnabledIfSystemProperty(named = "eval", matches = "true")
@SpringBootTest(properties = {
        "spring.security.oauth2.client.registration.github.client-id=eval",
        "spring.security.oauth2.client.registration.github.client-secret=eval"
})
@Import(TestcontainersConfiguration.class)
class RetrievalEvaluation {

    /** Override with -Deval.datasets=eval/a.json,eval/b.json */
    static final List<String> DATASETS = List.of(System.getProperty("eval.datasets",
            "eval/fixture-repo.json,eval/repopilot-self.json").split(","));
    static final String SHA = "0000000000000000000000000000000000000eva";

    record Question(String q, List<String> expected) {
    }

    record Dataset(String name, String description, String source, List<String> include, List<Question> questions) {
    }

    record QuestionResult(String question, List<String> expected, boolean vectorHit, boolean keywordHit,
                          boolean hybridHit, Integer hybridRank, List<String> hybridTopFiles, int citations,
                          int verifiedCitations, boolean grounded, String answer) {
    }

    record DatasetResult(String name, String description, int files, int chunks, int questions,
                         double vectorHitRate, double keywordHitRate, double hybridHitRate, double hybridMrr,
                         int citations, int verifiedCitations, double citationValidity, double groundedRate,
                         List<QuestionResult> details) {
    }

    @Autowired IndexingService indexing;
    @Autowired RepoRepository repos;
    @Autowired UserRepository users;
    @Autowired ChunkRepository chunks;
    @Autowired NvidiaEmbeddingClient embeddings;
    @Autowired NvidiaChatClient chat;
    @Autowired PromptBuilder prompts;
    @Autowired NvidiaProperties nvidia;
    @Autowired ObjectMapper json;
    @MockitoBean GitHubClient github;

    @Test
    void evaluate() throws Exception {
        List<DatasetResult> results = new ArrayList<>();
        for (String resource : DATASETS) {
            Dataset ds = json.readValue(getClass().getClassLoader().getResource(resource), Dataset.class);
            results.add(run(ds));
        }
        write(results);
    }

    private DatasetResult run(Dataset ds) throws Exception {
        System.out.printf("%n=== %s ===%n", ds.name());
        when(github.getRepo(anyString(), anyString(), anyString())).thenReturn(new GitHubRepo(
                1, ds.name(), "eval/" + ds.name(), new GitHubRepo.Owner("eval"), false, null, null, "main", Instant.now()));
        when(github.headSha(anyString(), anyString(), anyString(), anyString())).thenReturn(SHA);
        doAnswer(inv -> copySource(ds, inv.getArgument(4)))
                .when(github).downloadAndExtract(anyString(), anyString(), anyString(), anyString(), any());

        long userId = users.upsert(ds.name().hashCode() & 0x7fffffffL, "eval-" + ds.name(), null);
        long repoId = indexing.requestIndexing(userId, "unused-token", "eval", ds.name()).repo().id();
        Repo repo = awaitReady(repoId);
        System.out.printf("indexed %d files into %d chunks%n", repo.filesTotal(), repo.chunksTotal());

        List<QuestionResult> details = new ArrayList<>();
        for (Question q : ds.questions()) {
            float[] qv = embeddings.embedQuery(q.q());
            List<RetrievedChunk> vector = chunks.vectorSearch(repoId, qv, HybridRetriever.CANDIDATES);
            List<RetrievedChunk> keyword = chunks.keywordSearch(repoId, KeywordQuery.from(q.q()), HybridRetriever.CANDIDATES);
            List<RetrievedChunk> hybrid = HybridRetriever.fuseTop(vector, keyword);

            Integer rank = null;
            for (int i = 0; i < hybrid.size(); i++) {
                if (q.expected().contains(hybrid.get(i).path())) {
                    rank = i + 1;
                    break;
                }
            }

            List<RetrievedChunk> context = HybridRetriever.mergeAdjacent(hybrid);
            String answer = chat.stream(prompts.build(repo.fullName(), context, List.of(), q.q()), t -> { });
            var checked = CitationValidator.validate(CitationParser.parse(answer), context, "eval", ds.name(), SHA);
            int verified = (int) checked.stream().filter(CitationValidator.CheckedCitation::verified).count();
            boolean grounded = checked.stream().anyMatch(c -> c.verified() && q.expected().contains(c.path()));

            var r = new QuestionResult(q.q(), q.expected(), hit(vector, q), hit(keyword, q), rank != null, rank,
                    hybrid.stream().map(RetrievedChunk::path).distinct().toList(), checked.size(), verified, grounded,
                    answer);
            details.add(r);
            System.out.printf("[%s] vec=%s kw=%s hyb=%s rank=%s cites=%d/%d grounded=%s  %s%n",
                    ds.name(), mark(r.vectorHit()), mark(r.keywordHit()), mark(r.hybridHit()), rank,
                    verified, checked.size(), mark(grounded), q.q());
        }

        int n = details.size();
        int cites = details.stream().mapToInt(QuestionResult::citations).sum();
        int verified = details.stream().mapToInt(QuestionResult::verifiedCitations).sum();
        return new DatasetResult(ds.name(), ds.description(), repo.filesTotal(), repo.chunksTotal(), n,
                rate(details.stream().filter(QuestionResult::vectorHit).count(), n),
                rate(details.stream().filter(QuestionResult::keywordHit).count(), n),
                rate(details.stream().filter(QuestionResult::hybridHit).count(), n),
                details.stream().mapToDouble(d -> d.hybridRank() == null ? 0 : 1.0 / d.hybridRank()).sum() / n,
                cites, verified, cites == 0 ? 0 : (double) verified / cites,
                rate(details.stream().filter(QuestionResult::grounded).count(), n),
                details);
    }

    private static boolean hit(List<RetrievedChunk> ranking, Question q) {
        return ranking.stream().limit(HybridRetriever.TOP_K).anyMatch(c -> q.expected().contains(c.path()));
    }

    private static double rate(long hits, int n) {
        return n == 0 ? 0 : (double) hits / n;
    }

    private static String mark(boolean b) {
        return b ? "Y" : "-";
    }

    private Repo awaitReady(long repoId) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofMinutes(10).toNanos();
        while (System.nanoTime() < deadline) {
            Repo r = repos.findById(repoId).orElseThrow();
            if (r.status() == RepoStatus.READY) {
                return r;
            }
            if (r.status() == RepoStatus.FAILED) {
                throw new IllegalStateException("Indexing failed: " + r.error());
            }
            Thread.sleep(500);
        }
        throw new IllegalStateException("Indexing timed out");
    }

    /** Copies {@code source/include...} into the extraction dir, keeping paths relative to {@code source}. */
    private static TarballExtractor.Result copySource(Dataset ds, Path target) throws IOException {
        Path source = Path.of(ds.source()).toAbsolutePath().normalize();
        int count = 0;
        for (String include : ds.include()) {
            try (Stream<Path> files = Files.walk(source.resolve(include))) {
                for (Path f : files.filter(Files::isRegularFile).toList()) {
                    Path dest = target.resolve(source.relativize(f).toString());
                    Files.createDirectories(dest.getParent());
                    Files.copy(f, dest);
                    count++;
                }
            }
        }
        return new TarballExtractor.Result(target, count, 0, 0);
    }

    private void write(List<DatasetResult> results) throws IOException {
        Path dir = Path.of("eval");
        Files.createDirectories(dir);
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("date", LocalDate.now().toString());
        doc.put("chatModel", nvidia.chatModel());
        doc.put("embeddingModel", nvidia.embeddingModel());
        doc.put("embeddingDimensions", nvidia.embeddingDimensions());
        doc.put("datasets", results);
        json.copy().enable(SerializationFeature.INDENT_OUTPUT).writeValue(dir.resolve("results.json").toFile(), doc);

        StringBuilder md = new StringBuilder();
        md.append("# RepoPilot evaluation results\n\n")
                .append("Generated by `RetrievalEvaluation` on ").append(LocalDate.now())
                .append(" with chat model `").append(nvidia.chatModel()).append("` and embedding model `")
                .append(nvidia.embeddingModel()).append("` (").append(nvidia.embeddingDimensions()).append(" dims).\n\n")
                .append("| Dataset | Files | Chunks | Questions | Vector hit@8 | Keyword hit@8 | **Hybrid hit@8** | Hybrid MRR@8 | Citation validity | Grounded answers |\n")
                .append("|---|---|---|---|---|---|---|---|---|---|\n");
        for (DatasetResult r : results) {
            md.append(String.format(Locale.ROOT, "| %s | %d | %d | %d | %s | %s | **%s** | %.2f | %s (%d/%d) | %s |%n",
                    r.name(), r.files(), r.chunks(), r.questions(), pct(r.vectorHitRate()), pct(r.keywordHitRate()),
                    pct(r.hybridHitRate()), r.hybridMrr(), pct(r.citationValidity()), r.verifiedCitations(),
                    r.citations(), pct(r.groundedRate())));
        }
        md.append("""

                - **hit@8**: an expected file is among the top 8 retrieved chunks.
                - **MRR@8**: mean of 1/rank of the first chunk from an expected file (0 if none in the top 8).
                - **Citation validity**: share of `[path:start-end]` citations in generated answers whose range lies inside a retrieved chunk.
                - **Grounded answers**: answers with at least one verified citation into an expected file.

                """);
        for (DatasetResult r : results) {
            md.append("## ").append(r.name()).append("\n\n").append(r.description()).append("\n\n")
                    .append("| # | Question | Expected | Vector | Keyword | Hybrid (rank) | Citations verified | Grounded |\n")
                    .append("|---|---|---|---|---|---|---|---|\n");
            int i = 1;
            for (QuestionResult q : r.details()) {
                md.append(String.format("| %d | %s | %s | %s | %s | %s | %d/%d | %s |%n", i++, q.question(),
                        q.expected().stream().map(e -> "`" + e.substring(e.lastIndexOf('/') + 1) + "`")
                                .reduce((a, b) -> a + " or " + b).orElse(""),
                        mark(q.vectorHit()), mark(q.keywordHit()),
                        q.hybridHit() ? "Y (" + q.hybridRank() + ")" : "-",
                        q.verifiedCitations(), q.citations(), mark(q.grounded())));
            }
            md.append('\n');
        }
        Files.writeString(dir.resolve("results.md"), md.toString(), StandardCharsets.UTF_8);
        System.out.println("\n" + md);
    }

    private static String pct(double v) {
        return String.format(Locale.ROOT, "%.0f%%", v * 100);
    }
}
