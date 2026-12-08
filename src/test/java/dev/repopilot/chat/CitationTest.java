package dev.repopilot.chat;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

import dev.repopilot.chat.CitationParser.Citation;
import dev.repopilot.chat.CitationValidator.CheckedCitation;
import dev.repopilot.retrieval.RetrievedChunk;

class CitationTest {

    static final String SHA = "abc123def456";

    static final List<RetrievedChunk> CONTEXT = List.of(
            new RetrievedChunk(1, "src/main/java/com/acme/auth/JwtFilter.java", "java", 27, 46, "x"),
            new RetrievedChunk(2, "src/main/java/com/acme/auth/TokenService.java", "java", 40, 60, "x"),
            new RetrievedChunk(3, "src/main/java/com/acme/auth/TokenService.java", "java", 61, 70, "x"),
            new RetrievedChunk(4, "README.md", "markdown", 1, 20, "x"),
            new RetrievedChunk(5, "web/README.md", "markdown", 1, 5, "x"),
            new RetrievedChunk(6, "docs/My Guide.md", "markdown", 1, 9, "x"));

    // --- parser ---

    @Test
    void parsesStandardCitations() {
        String answer = "The filter rejects missing tokens [src/main/java/com/acme/auth/JwtFilter.java:33-36]. "
                + "Tokens expire [src/main/java/com/acme/auth/TokenService.java:55-57].";

        assertThat(CitationParser.parse(answer)).containsExactly(
                new Citation("src/main/java/com/acme/auth/JwtFilter.java", 33, 36),
                new Citation("src/main/java/com/acme/auth/TokenService.java", 55, 57));
    }

    @Test
    void parsesVariants() {
        String answer = """
                Single line [README.md:3]. With L prefix [a/B.java:L10-L12]. En dash [a/B.java:4–6].
                Backticks [`a/C.java`:7-8]. Two in one [a/D.java:1-2, a/E.java:3-4; a/F.java:5].
                Spaces [ a/G.java : 9 - 11 ].""";

        assertThat(CitationParser.parse(answer)).containsExactly(
                new Citation("README.md", 3, 3),
                new Citation("a/B.java", 10, 12),
                new Citation("a/B.java", 4, 6),
                new Citation("a/C.java", 7, 8),
                new Citation("a/D.java", 1, 2),
                new Citation("a/E.java", 3, 4),
                new Citation("a/F.java", 5, 5),
                new Citation("a/G.java", 9, 11));
    }

    @Test
    void ignoresNonCitations() {
        String answer = """
                A [markdown link](https://example.com), a slice `xs[1:3]`, a dict `d["k:1"]`,
                a time [at 10:30], a checkbox [x], and an index arr[i].""";

        assertThat(CitationParser.parse(answer)).isEmpty();
    }

    @Test
    void deduplicatesInOrder() {
        String answer = "[a/X.java:1-2] then [b/Y.java:3-4] then [a/X.java:1-2] again.";

        assertThat(CitationParser.parse(answer)).containsExactly(
                new Citation("a/X.java", 1, 2), new Citation("b/Y.java", 3, 4));
    }

    // --- validator ---

    private static CheckedCitation check(String path, int start, int end) {
        return CitationValidator.check(new Citation(path, start, end), CONTEXT, "acme", "shop", SHA);
    }

    @Test
    void citationInsideRetrievedChunkIsVerifiedWithGitHubLink() {
        CheckedCitation c = check("src/main/java/com/acme/auth/JwtFilter.java", 33, 36);

        assertThat(c.verified()).isTrue();
        assertThat(c.url()).isEqualTo(
                "https://github.com/acme/shop/blob/abc123def456/src/main/java/com/acme/auth/JwtFilter.java#L33-L36");
    }

    @Test
    void chunkBoundariesAreInclusive() {
        assertThat(check("src/main/java/com/acme/auth/JwtFilter.java", 27, 46).verified()).isTrue();
        assertThat(check("src/main/java/com/acme/auth/JwtFilter.java", 26, 30).verified()).isFalse();
        assertThat(check("src/main/java/com/acme/auth/JwtFilter.java", 40, 47).verified()).isFalse();
    }

    @Test
    void singleLineUsesSingleAnchor() {
        assertThat(check("README.md", 5, 5).url()).endsWith("/README.md#L5");
    }

    @Test
    void rangeSpanningTwoChunksIsUnverified() {
        // 40-60 and 61-70 are separate chunks in the prompt: the range isn't inside either one
        CheckedCitation c = check("src/main/java/com/acme/auth/TokenService.java", 58, 63);

        assertThat(c.verified()).isFalse();
        assertThat(c.url()).isNull();
    }

    @Test
    void fileNotInContextIsUnverified() {
        CheckedCitation c = check("src/main/java/com/acme/billing/Invoice.java", 1, 5);

        assertThat(c.verified()).isFalse();
        assertThat(c.path()).isEqualTo("src/main/java/com/acme/billing/Invoice.java");
    }

    @Test
    void invertedRangeIsUnverified() {
        assertThat(check("src/main/java/com/acme/auth/JwtFilter.java", 40, 30).verified()).isFalse();
    }

    @Test
    void uniqueFileNameSuffixResolvesToFullPath() {
        CheckedCitation c = check("JwtFilter.java", 30, 31);

        assertThat(c.verified()).isTrue();
        assertThat(c.path()).isEqualTo("src/main/java/com/acme/auth/JwtFilter.java");
        assertThat(c.raw()).isEqualTo("JwtFilter.java:30-31");
        assertThat(c.url()).contains("/src/main/java/com/acme/auth/JwtFilter.java#L30-L31");
    }

    @Test
    void ambiguousOrPartialNamesAreNotResolved() {
        // README.md exists exactly at the root, so the exact match wins over web/README.md
        assertThat(check("README.md", 2, 3).path()).isEqualTo("README.md");
        // "Filter.java" is not a whole path segment of JwtFilter.java
        assertThat(check("Filter.java", 30, 31).verified()).isFalse();
        assertThat(CitationValidator.resolvePath("auth/TokenService.java", CONTEXT))
                .isEqualTo("src/main/java/com/acme/auth/TokenService.java");
        assertThat(CitationValidator.resolvePath("./README.md", CONTEXT)).isEqualTo("README.md");
    }

    @Test
    void urlEncodesPathSegments() {
        assertThat(check("docs/My Guide.md", 2, 4).url())
                .isEqualTo("https://github.com/acme/shop/blob/abc123def456/docs/My%20Guide.md#L2-L4");
    }

    @Test
    void validateKeepsOrder() {
        var results = CitationValidator.validate(CitationParser.parse(
                "[README.md:1-2] and [nope/X.java:1-2] and [JwtFilter.java:28-29]"), CONTEXT, "acme", "shop", SHA);

        assertThat(results).extracting(CheckedCitation::verified).containsExactly(true, false, true);
    }
}
