package dev.repopilot.indexing;

import java.util.List;

import org.springframework.stereotype.Component;

/** Picks the chunker for a file by language. */
@Component
public class Chunkers {

    private final LineWindowChunker lineWindows;
    private final JavaAstChunker java;
    private final MarkdownChunker markdown;

    public Chunkers(LineWindowChunker lineWindows, JavaAstChunker java, MarkdownChunker markdown) {
        this.lineWindows = lineWindows;
        this.java = java;
        this.markdown = markdown;
    }

    public List<Chunk> chunk(String path, String text) {
        String language = Languages.detect(path);
        return switch (language) {
            case "java" -> java.chunk(path, text);
            case "markdown" -> markdown.chunk(path, text);
            default -> lineWindows.chunk(path, language, text);
        };
    }
}
