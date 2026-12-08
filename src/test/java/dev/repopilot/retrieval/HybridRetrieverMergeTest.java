package dev.repopilot.retrieval;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

import org.junit.jupiter.api.Test;

class HybridRetrieverMergeTest {

    /** Chunk whose content is "L{n}" for each line n, so merged content is easy to check. */
    static RetrievedChunk chunk(long id, String path, int start, int end) {
        String content = IntStream.rangeClosed(start, end).mapToObj(i -> "L" + i).collect(Collectors.joining("\n"));
        return new RetrievedChunk(id, path, "java", start, end, content);
    }

    static String expected(int start, int end) {
        return chunk(0, "x", start, end).content();
    }

    @Test
    void overlappingRangesInSameFileMerge() {
        var merged = HybridRetriever.mergeAdjacent(List.of(chunk(1, "A.java", 1, 60), chunk(2, "A.java", 51, 110)));

        assertThat(merged).singleElement().satisfies(c -> {
            assertThat(c.startLine()).isEqualTo(1);
            assertThat(c.endLine()).isEqualTo(110);
            assertThat(c.content()).isEqualTo(expected(1, 110));
        });
    }

    @Test
    void adjacentRangesMergeButGapsDoNot() {
        var merged = HybridRetriever.mergeAdjacent(List.of(
                chunk(1, "A.java", 10, 20), chunk(2, "A.java", 21, 30), chunk(3, "A.java", 32, 40)));

        assertThat(merged).extracting(c -> c.startLine() + "-" + c.endLine()).containsExactly("10-30", "32-40");
        assertThat(merged.getFirst().content()).isEqualTo(expected(10, 30));
    }

    @Test
    void containedRangeIsAbsorbed() {
        var merged = HybridRetriever.mergeAdjacent(List.of(chunk(1, "A.java", 1, 60), chunk(2, "A.java", 20, 30)));

        assertThat(merged).singleElement().satisfies(c -> assertThat(c.content()).isEqualTo(expected(1, 60)));
    }

    @Test
    void differentFilesNeverMergeAndRankOrderIsKept() {
        // ranked: B first, then A (lower part), then A (upper part, adjacent) -> merged A takes rank 1
        var merged = HybridRetriever.mergeAdjacent(List.of(
                chunk(1, "B.py", 1, 10), chunk(2, "A.java", 30, 40), chunk(3, "C.md", 1, 5), chunk(4, "A.java", 20, 29)));

        assertThat(merged).extracting(c -> c.path() + ":" + c.startLine() + "-" + c.endLine())
                .containsExactly("B.py:1-10", "A.java:20-40", "C.md:1-5");
        assertThat(merged.get(1).content()).isEqualTo(expected(20, 40));
    }

    @Test
    void keywordQueryOrsUsefulTerms() {
        assertThat(KeywordQuery.from("How does the JwtFilter validate tokens?"))
                .isEqualTo("jwtfilter or validate or tokens");
        assertThat(KeywordQuery.from("what is BULK_THRESHOLD used for")).isEqualTo("bulk_threshold");
        assertThat(KeywordQuery.from("how does it work?")).isEmpty();
        assertThat(KeywordQuery.from("token token TOKEN")).isEqualTo("token");
    }
}
