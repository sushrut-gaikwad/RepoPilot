package dev.repopilot.indexing;

import java.util.ArrayList;
import java.util.List;

/** Line handling shared by the chunkers. Lines are numbered the way editors and GitHub number them. */
public final class TextLines {

    private TextLines() {
    }

    /**
     * Splits on {@code \n}, {@code \r\n} or {@code \r}. A trailing line terminator does not start a new
     * line, so {@code "a\nb\n"} and {@code "a\nb"} both have 2 lines. Empty text has 0 lines.
     */
    public static List<String> split(String text) {
        if (text.isEmpty()) {
            return List.of();
        }
        String normalized = normalize(text);
        String[] parts = normalized.split("\n", -1);
        int count = normalized.endsWith("\n") ? parts.length - 1 : parts.length;
        List<String> lines = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            lines.add(parts[i]);
        }
        return lines;
    }

    public static String normalize(String text) {
        return text.replace("\r\n", "\n").replace('\r', '\n');
    }

    /**
     * Builds chunks for the given ranges, trimming blank lines at the edges of each range and dropping
     * ranges that are blank or hold no letters or digits.
     */
    public static List<Chunk> toChunks(String path, String language, List<String> lines, List<LineRange> ranges) {
        List<Chunk> chunks = new ArrayList<>(ranges.size());
        for (LineRange r : ranges) {
            int s = r.start();
            int e = r.end();
            while (s <= e && lines.get(s - 1).isBlank()) {
                s++;
            }
            while (e >= s && lines.get(e - 1).isBlank()) {
                e--;
            }
            if (s > e) {
                continue;
            }
            String content = String.join("\n", lines.subList(s - 1, e));
            if (content.chars().noneMatch(Character::isLetterOrDigit)) {
                continue; // e.g. a lone closing brace
            }
            chunks.add(new Chunk(path, language, s, e, content));
        }
        return chunks;
    }

    /**
     * Greedily packs contiguous segments into chunks of at most {@code window} lines. A segment longer
     * than {@code maxSingle} is split by {@code splitter}; one between window and maxSingle stays whole.
     */
    public static List<LineRange> pack(List<LineRange> segments, int window, int maxSingle,
                                       java.util.function.Function<LineRange, List<LineRange>> splitter) {
        List<LineRange> out = new ArrayList<>();
        int packStart = -1;
        int packEnd = -1;
        for (LineRange seg : segments) {
            if (seg.length() > maxSingle) {
                if (packStart > 0) {
                    out.add(new LineRange(packStart, packEnd));
                    packStart = -1;
                }
                out.addAll(splitter.apply(seg));
                continue;
            }
            if (packStart < 0) {
                packStart = seg.start();
                packEnd = seg.end();
            } else if (seg.end() - packStart + 1 <= window) {
                packEnd = seg.end();
            } else {
                out.add(new LineRange(packStart, packEnd));
                packStart = seg.start();
                packEnd = seg.end();
            }
        }
        if (packStart > 0) {
            out.add(new LineRange(packStart, packEnd));
        }
        return out;
    }
}
