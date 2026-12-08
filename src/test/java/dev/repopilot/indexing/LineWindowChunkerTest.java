package dev.repopilot.indexing;

import static dev.repopilot.indexing.ChunkAssertions.lines;
import static dev.repopilot.indexing.ChunkAssertions.ranges;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

class LineWindowChunkerTest {

    private final LineWindowChunker defaults = new LineWindowChunker(60, 10);
    private final LineWindowChunker small = new LineWindowChunker(10, 2);

    @Test
    void shortFileWithoutTrailingNewlineIsOneChunk() {
        List<Chunk> chunks = defaults.chunk("a.py", "python", "a = 1\nb = 2\nc = 3");

        assertThat(chunks).singleElement().satisfies(c -> {
            assertThat(c.startLine()).isEqualTo(1);
            assertThat(c.endLine()).isEqualTo(3);
            assertThat(c.content()).isEqualTo("a = 1\nb = 2\nc = 3");
            assertThat(c.path()).isEqualTo("a.py");
            assertThat(c.language()).isEqualTo("python");
        });
    }

    @Test
    void trailingNewlineDoesNotAddALine() {
        List<Chunk> chunks = defaults.chunk("a.py", "python", "a = 1\nb = 2\nc = 3\n");

        assertThat(ranges(chunks)).containsExactly("1-3");
        assertThat(chunks.getFirst().content()).isEqualTo("a = 1\nb = 2\nc = 3");
    }

    @Test
    void crlfLineEndingsCountLikeLf() {
        List<Chunk> chunks = defaults.chunk("a.txt", "text", "one\r\ntwo\r\n\r\nfour\r\n");

        assertThat(ranges(chunks)).containsExactly("1-4");
        assertThat(chunks.getFirst().content()).isEqualTo("one\ntwo\n\nfour").doesNotContain("\r");
    }

    @Test
    void leadingAndTrailingBlankLinesAreTrimmed() {
        List<Chunk> chunks = defaults.chunk("a.txt", "text", "\n\nx = 1\ny = 2\n\n\n");

        assertThat(ranges(chunks)).containsExactly("3-4");
        assertThat(chunks.getFirst().content()).isEqualTo("x = 1\ny = 2");
    }

    @Test
    void emptyOrBlankFilesProduceNoChunks() {
        assertThat(defaults.chunk("a", "text", "")).isEmpty();
        assertThat(defaults.chunk("a", "text", "\n  \n\t\n")).isEmpty();
    }

    @Test
    void longFileWithoutBoundariesUsesFixedWindowsWithOverlap() {
        String text = lines(130, i -> "    stmt" + i + "();");

        List<Chunk> chunks = defaults.chunk("Long.kt", "kotlin", text);

        assertThat(ranges(chunks)).containsExactly("1-60", "51-110", "101-130");
        assertThat(chunks.get(0).content()).startsWith("    stmt1();").endsWith("    stmt60();");
        assertThat(chunks.get(1).content()).startsWith("    stmt51();").endsWith("    stmt110();");
        assertThat(chunks.get(2).content()).startsWith("    stmt101();").endsWith("    stmt130();");
        assertThat(chunks.get(2).content().split("\n")).hasSize(30);
    }

    @Test
    void prefersToBreakAtBlankLine() {
        // line 8 is blank; everything else is indented code
        String text = lines(25, i -> i == 8 ? "" : "    x" + i + " = " + i);

        List<Chunk> chunks = small.chunk("a.py", "python", text);

        // window 1-8 ends at the blank line (trimmed to 1-7), then 2-line overlap
        assertThat(ranges(chunks)).containsExactly("1-7", "7-16", "15-24", "23-25");
    }

    @Test
    void prefersToBreakBeforeTopLevelDeclaration() {
        // def at lines 1, 9, 17; 7 indented body lines each
        String text = lines(24, i -> (i - 1) % 8 == 0 ? "def f" + i + "():" : "    pass  # " + i);

        List<Chunk> chunks = small.chunk("a.py", "python", text);

        assertThat(ranges(chunks)).containsExactly("1-8", "7-16", "15-24");
        assertThat(chunks.get(1).content()).contains("def f9():");
    }

    @Test
    void rangesWithinASpan() {
        List<String> ls = TextLines.split(lines(100, i -> "    l" + i));

        assertThat(small.ranges(ls, new LineRange(31, 50)))
                .containsExactly(new LineRange(31, 40), new LineRange(39, 48), new LineRange(47, 50));
    }

    @Test
    void textLinesSplit() {
        assertThat(TextLines.split("a\nb")).containsExactly("a", "b");
        assertThat(TextLines.split("a\nb\n")).containsExactly("a", "b");
        assertThat(TextLines.split("a\r\nb\rc")).containsExactly("a", "b", "c");
        assertThat(TextLines.split("\n")).containsExactly("");
        assertThat(TextLines.split("")).isEmpty();
    }
}
