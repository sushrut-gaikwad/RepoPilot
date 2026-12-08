package dev.repopilot.retrieval;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import dev.repopilot.llm.NvidiaEmbeddingClient;

/**
 * Hybrid retrieval: vector top-20 (question embedded as {@code query}) + full-text top-20, fused with
 * RRF (k=60), top 8 kept, then overlapping or adjacent ranges in the same file merged.
 */
@Service
public class HybridRetriever {

    private static final Logger log = LoggerFactory.getLogger(HybridRetriever.class);

    public static final int CANDIDATES = 20;
    public static final int TOP_K = 8;

    private final NvidiaEmbeddingClient embeddings;
    private final ChunkRepository chunks;

    public HybridRetriever(NvidiaEmbeddingClient embeddings, ChunkRepository chunks) {
        this.embeddings = embeddings;
        this.chunks = chunks;
    }

    public List<RetrievedChunk> retrieve(long repositoryId, String question) {
        long start = System.nanoTime();
        float[] q = embeddings.embedQuery(question);
        List<RetrievedChunk> vector = chunks.vectorSearch(repositoryId, q, CANDIDATES);
        List<RetrievedChunk> keyword = chunks.keywordSearch(repositoryId, KeywordQuery.from(question), CANDIDATES);

        List<RetrievedChunk> top = fuseTop(vector, keyword);
        List<RetrievedChunk> merged = mergeAdjacent(top);
        log.info("[repo {}] stage=retrieve took {} ms: vector={} keyword={} fused={} merged={}", repositoryId,
                (System.nanoTime() - start) / 1_000_000, vector.size(), keyword.size(), top.size(), merged.size());
        return merged;
    }

    /** RRF (k=60) over the two rankings, best {@value #TOP_K} chunks. */
    public static List<RetrievedChunk> fuseTop(List<RetrievedChunk> vector, List<RetrievedChunk> keyword) {
        return ReciprocalRankFusion.fuse(List.of(vector, keyword), RetrievedChunk::id, ReciprocalRankFusion.DEFAULT_K)
                .stream()
                .limit(TOP_K)
                .map(ReciprocalRankFusion.Scored::item)
                .toList();
    }

    /**
     * Merges chunks of the same file whose ranges overlap or touch. The merged chunk takes the position
     * of its best-ranked part, so the input ranking is preserved.
     */
    public static List<RetrievedChunk> mergeAdjacent(List<RetrievedChunk> ranked) {
        Map<String, List<Integer>> rankByPath = new LinkedHashMap<>();
        for (int i = 0; i < ranked.size(); i++) {
            rankByPath.computeIfAbsent(ranked.get(i).path(), p -> new ArrayList<>()).add(i);
        }
        record Ranked(int rank, RetrievedChunk chunk) {
        }
        List<Ranked> out = new ArrayList<>();
        for (List<Integer> idxs : rankByPath.values()) {
            List<Ranked> parts = idxs.stream().map(i -> new Ranked(i, ranked.get(i)))
                    .sorted(Comparator.comparingInt(r -> r.chunk().startLine())).toList();
            Ranked cur = parts.getFirst();
            for (Ranked next : parts.subList(1, parts.size())) {
                if (next.chunk().startLine() <= cur.chunk().endLine() + 1) {
                    cur = new Ranked(Math.min(cur.rank(), next.rank()), union(cur.chunk(), next.chunk()));
                } else {
                    out.add(cur);
                    cur = next;
                }
            }
            out.add(cur);
        }
        return out.stream().sorted(Comparator.comparingInt(Ranked::rank)).map(Ranked::chunk).toList();
    }

    /** {@code a.start <= b.start <= a.end + 1}: append b's lines past a's end. */
    static RetrievedChunk union(RetrievedChunk a, RetrievedChunk b) {
        if (b.endLine() <= a.endLine()) {
            return a;
        }
        List<String> lines = new ArrayList<>(a.lines());
        List<String> bLines = b.lines();
        int skip = a.endLine() + 1 - b.startLine();
        lines.addAll(bLines.subList(skip, bLines.size()));
        return new RetrievedChunk(a.id(), a.path(), a.language(), a.startLine(), b.endLine(), String.join("\n", lines));
    }
}
