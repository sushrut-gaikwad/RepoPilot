package dev.repopilot.indexing;

import static dev.repopilot.indexing.ChunkAssertions.ranges;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;

import org.junit.jupiter.api.Test;

class MarkdownChunkerTest {

    private static final String DOC = String.join("\n",
            "# Title",              // 1
            "Intro text.",          // 2
            "",                     // 3
            "## Install",           // 4
            "Run it.",              // 5
            "```bash",              // 6
            "# not a heading",      // 7
            "```",                  // 8
            "",                     // 9
            "## Usage",             // 10
            "Use it.");             // 11

    private final LineWindowChunker windows = new LineWindowChunker(10, 2);

    @Test
    void sectionsStartAtHeadingsAndIgnoreFencedCode() {
        assertThat(MarkdownChunker.sections(TextLines.split(DOC)))
                .containsExactly(new LineRange(1, 3), new LineRange(4, 9), new LineRange(10, 11));
    }

    @Test
    void eachSectionIsAChunkWhenWindowIsSmall() {
        List<Chunk> chunks = new MarkdownChunker(windows, 5).chunk("README.md", DOC);

        // 1-3 and 4-9 don't fit together in 5 lines; trailing blank lines are trimmed
        assertThat(ranges(chunks)).containsExactly("1-2", "4-8", "10-11");
        assertThat(chunks.get(1).content()).startsWith("## Install").endsWith("```");
        assertThat(chunks).allSatisfy(c -> assertThat(c.language()).isEqualTo("markdown"));
    }

    @Test
    void smallSectionsArePackedUpToTheWindow() {
        List<Chunk> chunks = new MarkdownChunker(windows, 10).chunk("README.md", DOC);

        assertThat(ranges(chunks)).containsExactly("1-8", "10-11");
    }

    @Test
    void longSectionFallsBackToWindows() {
        String doc = "# Big\n" + ChunkAssertions.lines(24, i -> "text line " + i);

        List<Chunk> chunks = new MarkdownChunker(windows, 10).chunk("doc.md", doc);

        // 25 lines, no blank lines: but "text line N" lines are non-indented, so each is a
        // natural boundary and windows end at the hard limit
        assertThat(ranges(chunks)).containsExactly("1-10", "9-18", "17-25");
    }

    @Test
    void crlfDocument() {
        List<Chunk> chunks = new MarkdownChunker(windows, 5).chunk("README.md", DOC.replace("\n", "\r\n"));

        assertThat(ranges(chunks)).containsExactly("1-2", "4-8", "10-11");
    }
}
