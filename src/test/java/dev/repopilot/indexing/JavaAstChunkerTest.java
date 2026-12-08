package dev.repopilot.indexing;

import static dev.repopilot.indexing.ChunkAssertions.ranges;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;

class JavaAstChunkerTest {

    private final LineWindowChunker windows = new LineWindowChunker(20, 5);
    private final JavaAstChunker chunker = new JavaAstChunker(windows, 20, 40);

    /**
     * 86 lines:
     * 1-8 package/imports/class header/fields, 9-20 first() with Javadoc on 9,
     * 22-33 second() with Javadoc on 22, 35-84 longOne() (50 lines), 86 closing brace.
     */
    static String bigClass(String eol) {
        List<String> l = new ArrayList<>();
        l.add("package demo;");                         // 1
        l.add("");                                      // 2
        l.add("import java.util.List;");                // 3
        l.add("");                                      // 4
        l.add("public class Big {");                    // 5
        l.add("    private final int a = 1;");          // 6
        l.add("    private final int b = 2;");          // 7
        l.add("");                                      // 8
        l.add("    /** First. */");                     // 9
        l.add("    public int first() {");              // 10
        for (int i = 11; i <= 18; i++) {
            l.add("        int v" + i + " = " + i + ";");
        }
        l.add("        return 0;");                     // 19
        l.add("    }");                                 // 20
        l.add("");                                      // 21
        l.add("    /** Second. */");                    // 22
        l.add("    public int second() {");             // 23
        for (int i = 24; i <= 31; i++) {
            l.add("        int w" + i + " = " + i + ";");
        }
        l.add("        return 1;");                     // 32
        l.add("    }");                                 // 33
        l.add("");                                      // 34
        l.add("    public void longOne() {");           // 35
        for (int i = 36; i <= 83; i++) {
            l.add("        counter(" + i + ");");
        }
        l.add("    }");                                 // 84
        l.add("");                                      // 85
        l.add("}");                                     // 86
        return String.join(eol, l) + eol;
    }

    @Test
    void smallFileIsASingleChunk() {
        String src = "package demo;\n\npublic class Small {\n    int x() { return 1; }\n}\n";

        List<Chunk> chunks = chunker.chunk("src/Small.java", src);

        assertThat(ranges(chunks)).containsExactly("1-5");
        assertThat(chunks.getFirst().language()).isEqualTo("java");
        assertThat(chunks.getFirst().content()).endsWith("}");
    }

    @Test
    void splitsOnMethodBoundariesIncludingJavadoc() {
        List<Chunk> chunks = chunker.chunk("src/Big.java", bigClass("\n"));

        assertThat(ranges(chunks)).containsExactly(
                "1-20",   // header + fields packed with first() (fits the 20-line window)
                "22-33",  // second(), starting at its Javadoc
                "35-54", "50-69", "65-84"); // longOne() exceeds 40 lines -> windows inside the method
        assertThat(chunks.get(0).content()).startsWith("package demo;").endsWith("    }");
        assertThat(chunks.get(1).content()).startsWith("    /** Second. */").endsWith("    }");
        assertThat(chunks.get(2).content()).startsWith("    public void longOne() {");
        assertThat(chunks.get(4).content()).endsWith("        counter(83);\n    }");
        // the lone closing brace of the class (line 86) is not a chunk
        assertThat(chunks).noneMatch(c -> c.startLine() == 86);
    }

    @Test
    void crlfSourceGivesSameLineNumbers() {
        List<Chunk> lf = chunker.chunk("Big.java", bigClass("\n"));
        List<Chunk> crlf = chunker.chunk("Big.java", bigClass("\r\n"));

        assertThat(ranges(crlf)).isEqualTo(ranges(lf));
        assertThat(crlf).allSatisfy(c -> assertThat(c.content()).doesNotContain("\r"));
    }

    @Test
    void contentMatchesSourceLinesExactly() {
        String src = bigClass("\n");
        List<String> lines = TextLines.split(src);

        for (Chunk c : chunker.chunk("Big.java", src)) {
            assertThat(c.content()).isEqualTo(String.join("\n", lines.subList(c.startLine() - 1, c.endLine())));
        }
    }

    @Test
    void unparseableJavaFallsBackToLineWindows() {
        String broken = ChunkAssertions.lines(45, i -> i == 1 ? "public class Broken { void x( {" : "    junk" + i + "(");

        List<Chunk> chunks = chunker.chunk("Broken.java", broken);

        assertThat(ranges(chunks)).isEqualTo(ranges(windows.chunk("Broken.java", "java", broken)));
        assertThat(ranges(chunks)).containsExactly("1-20", "16-35", "31-45");
    }

    @Test
    void largeNestedClassIsSplitByItsMembers() {
        List<String> l = new ArrayList<>();
        l.add("public class Outer {");                    // 1
        l.add("    static class Inner {");               // 2
        for (int m = 0; m < 4; m++) {                     // 4 methods x 12 lines = lines 3-50
            l.add("        void m" + m + "() {");
            for (int i = 0; i < 10; i++) {
                l.add("            call(" + m + ", " + i + ");");
            }
            l.add("        }");
        }
        l.add("    }");                                   // 51
        l.add("}");                                       // 52
        String src = String.join("\n", l);

        List<Chunk> chunks = chunker.chunk("Outer.java", src);

        // Inner (2-51) is longer than 40 lines, so its methods become segments: 1-2 glue + m0 (3-14)
        // pack to 1-14, m1 15-26, m2 27-38, m3 39-50 packed with the closing braces 51-52
        assertThat(ranges(chunks)).containsExactly("1-14", "15-26", "27-38", "39-52");
    }
}
