package dev.repopilot.indexing;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import dev.repopilot.config.IndexingProperties;

/**
 * Splits Markdown into heading sections ({@code #} to {@code ######}, ignoring lines inside fenced code
 * blocks). Small adjacent sections are packed up to the window; long sections fall back to windows.
 */
@Component
public class MarkdownChunker {

    private static final Pattern HEADING = Pattern.compile("^ {0,3}#{1,6}(\\s|$)");
    private static final Pattern FENCE = Pattern.compile("^ {0,3}(```|~~~)");

    private final LineWindowChunker windows;
    private final int window;

    @Autowired
    public MarkdownChunker(IndexingProperties props, LineWindowChunker windows) {
        this(windows, props.windowLines());
    }

    public MarkdownChunker(LineWindowChunker windows, int window) {
        this.windows = windows;
        this.window = window;
    }

    public List<Chunk> chunk(String path, String text) {
        List<String> lines = TextLines.split(text);
        if (lines.isEmpty()) {
            return List.of();
        }
        List<LineRange> sections = sections(lines);
        List<LineRange> packed = TextLines.pack(sections, window, window, seg -> windows.ranges(lines, seg));
        return TextLines.toChunks(path, "markdown", lines, packed);
    }

    static List<LineRange> sections(List<String> lines) {
        List<LineRange> out = new ArrayList<>();
        int sectionStart = 1;
        boolean inFence = false;
        for (int i = 0; i < lines.size(); i++) {
            String line = lines.get(i);
            if (FENCE.matcher(line).find()) {
                inFence = !inFence;
                continue;
            }
            int lineNo = i + 1;
            if (!inFence && lineNo > sectionStart && HEADING.matcher(line).find()) {
                out.add(new LineRange(sectionStart, lineNo - 1));
                sectionStart = lineNo;
            }
        }
        out.add(new LineRange(sectionStart, lines.size()));
        return out;
    }
}
