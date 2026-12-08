package dev.repopilot.indexing;

import java.util.ArrayList;
import java.util.List;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import dev.repopilot.config.IndexingProperties;

/**
 * Fixed-size line windows (default 60 lines, 10 overlap). Within the second half of a window it
 * prefers to end just before a blank line or a new top-level declaration, so chunks tend to hold
 * whole functions or paragraphs.
 */
@Component
public class LineWindowChunker {

    private final int window;
    private final int overlap;

    @Autowired
    public LineWindowChunker(IndexingProperties props) {
        this(props.windowLines(), props.overlapLines());
    }

    public LineWindowChunker(int window, int overlap) {
        if (window < 2 || overlap < 0 || overlap >= window) {
            throw new IllegalArgumentException("window must be >= 2 and overlap < window");
        }
        this.window = window;
        this.overlap = overlap;
    }

    public List<Chunk> chunk(String path, String language, String text) {
        List<String> lines = TextLines.split(text);
        if (lines.isEmpty()) {
            return List.of();
        }
        return TextLines.toChunks(path, language, lines, ranges(lines, new LineRange(1, lines.size())));
    }

    /** Window ranges covering {@code span} (1-based inclusive) of {@code lines}. */
    public List<LineRange> ranges(List<String> lines, LineRange span) {
        List<LineRange> out = new ArrayList<>();
        // 0-based half-open indexes internally
        int from = span.start() - 1;
        int to = span.end();
        int start = from;
        while (start < to) {
            int hardEnd = Math.min(start + window, to);
            int end = hardEnd == to ? to : bestBreak(lines, start, hardEnd);
            out.add(new LineRange(start + 1, end));
            if (end >= to) {
                break;
            }
            start = Math.max(end - overlap, start + 1);
        }
        return out;
    }

    /** Latest exclusive end in [start + window/2, hardEnd] that falls on a natural boundary. */
    private int bestBreak(List<String> lines, int start, int hardEnd) {
        int min = start + Math.max(1, window / 2);
        for (int b = hardEnd; b >= min; b--) {
            if (lines.get(b - 1).isBlank() || isTopLevelStart(lines.get(b))) {
                return b;
            }
        }
        return hardEnd;
    }

    /** Non-indented code line that is not a closing bracket: a new top-level statement or declaration. */
    static boolean isTopLevelStart(String line) {
        if (line.isEmpty()) {
            return false;
        }
        char c = line.charAt(0);
        return !Character.isWhitespace(c) && c != '}' && c != ')' && c != ']';
    }
}
