package dev.repopilot.indexing;

import java.util.List;

final class ChunkAssertions {

    private ChunkAssertions() {
    }

    /** "start-end" for each chunk, for compact exact assertions. */
    static List<String> ranges(List<Chunk> chunks) {
        return chunks.stream().map(c -> c.startLine() + "-" + c.endLine()).toList();
    }

    /** Lines joined with \n; each line from the generator, numbered 1..n. */
    static String lines(int n, java.util.function.IntFunction<String> line) {
        StringBuilder sb = new StringBuilder();
        for (int i = 1; i <= n; i++) {
            sb.append(line.apply(i)).append('\n');
        }
        return sb.toString();
    }
}
