package dev.repopilot.indexing;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import com.github.javaparser.JavaParser;
import com.github.javaparser.ParseResult;
import com.github.javaparser.ParserConfiguration;
import com.github.javaparser.ast.CompilationUnit;
import com.github.javaparser.ast.Node;
import com.github.javaparser.ast.body.BodyDeclaration;
import com.github.javaparser.ast.body.CallableDeclaration;
import com.github.javaparser.ast.body.TypeDeclaration;

import dev.repopilot.config.IndexingProperties;

/**
 * Splits Java source on class and method boundaries using JavaParser.
 *
 * <p>Each method, constructor and nested type is a segment (its Javadoc included); the code between
 * them (package, imports, fields, class headers) forms glue segments. Adjacent small segments are
 * packed up to the window size, so getters and fields share a chunk while a large method gets its own.
 * Methods longer than {@code maxAstChunkLines} and files that don't parse fall back to line windows.
 */
@Component
public class JavaAstChunker {

    private static final Logger log = LoggerFactory.getLogger(JavaAstChunker.class);

    private final LineWindowChunker windows;
    private final int window;
    private final int maxChunkLines;

    @Autowired
    public JavaAstChunker(IndexingProperties props, LineWindowChunker windows) {
        this(windows, props.windowLines(), props.maxAstChunkLines());
    }

    public JavaAstChunker(LineWindowChunker windows, int window, int maxChunkLines) {
        this.windows = windows;
        this.window = window;
        this.maxChunkLines = maxChunkLines;
    }

    public List<Chunk> chunk(String path, String text) {
        List<String> lines = TextLines.split(text);
        if (lines.isEmpty()) {
            return List.of();
        }
        LineRange whole = new LineRange(1, lines.size());
        if (lines.size() <= window) {
            return TextLines.toChunks(path, "java", lines, List.of(whole));
        }
        List<LineRange> members;
        try {
            members = memberRanges(TextLines.normalize(text), lines.size());
        } catch (RuntimeException e) {
            members = null;
        }
        if (members == null) {
            log.debug("Java parse failed, using line windows: {}", path);
            return TextLines.toChunks(path, "java", lines, windows.ranges(lines, whole));
        }
        List<LineRange> segments = withGlue(members, lines.size());
        List<LineRange> packed = TextLines.pack(segments, window, maxChunkLines, seg -> windows.ranges(lines, seg));
        return TextLines.toChunks(path, "java", lines, packed);
    }

    /** Sorted, non-overlapping ranges of callables and (small) nested types; null if parsing failed. */
    private List<LineRange> memberRanges(String source, int lineCount) {
        JavaParser parser = new JavaParser(new ParserConfiguration()
                .setLanguageLevel(ParserConfiguration.LanguageLevel.JAVA_21));
        ParseResult<CompilationUnit> result = parser.parse(source);
        if (!result.isSuccessful() || result.getResult().isEmpty()) {
            return null;
        }
        List<LineRange> out = new ArrayList<>();
        for (TypeDeclaration<?> type : result.getResult().get().getTypes()) {
            collectMembers(type, out, lineCount);
        }
        out.sort(Comparator.comparingInt(LineRange::start));
        // drop anything that overlaps its predecessor (defensive; members of one type never overlap)
        List<LineRange> clean = new ArrayList<>();
        for (LineRange r : out) {
            if (clean.isEmpty() || r.start() > clean.getLast().end()) {
                clean.add(r);
            }
        }
        return clean;
    }

    private void collectMembers(TypeDeclaration<?> type, List<LineRange> out, int lineCount) {
        for (BodyDeclaration<?> member : type.getMembers()) {
            LineRange r = rangeWithComment(member, lineCount);
            if (r == null) {
                continue;
            }
            if (member instanceof TypeDeclaration<?> nested && r.length() > maxChunkLines) {
                collectMembers(nested, out, lineCount); // big inner class: split by its members
            } else if (member instanceof CallableDeclaration<?> || member instanceof TypeDeclaration<?>) {
                out.add(r);
            }
            // fields and initializers stay in the glue between members
        }
    }

    private static LineRange rangeWithComment(Node node, int lineCount) {
        if (node.getRange().isEmpty()) {
            return null;
        }
        int start = node.getRange().get().begin.line;
        int end = node.getRange().get().end.line;
        if (node.getComment().isPresent() && node.getComment().get().getRange().isPresent()) {
            start = Math.min(start, node.getComment().get().getRange().get().begin.line);
        }
        end = Math.min(end, lineCount);
        return start >= 1 && end >= start ? new LineRange(start, end) : null;
    }

    /** Fills the gaps between members so the segments cover lines 1..lineCount contiguously. */
    static List<LineRange> withGlue(List<LineRange> members, int lineCount) {
        List<LineRange> segments = new ArrayList<>();
        int next = 1;
        for (LineRange m : members) {
            if (m.start() > next) {
                segments.add(new LineRange(next, m.start() - 1));
            }
            segments.add(m);
            next = m.end() + 1;
        }
        if (next <= lineCount) {
            segments.add(new LineRange(next, lineCount));
        }
        return segments;
    }
}
