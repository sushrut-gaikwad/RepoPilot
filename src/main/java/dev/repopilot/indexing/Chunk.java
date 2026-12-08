package dev.repopilot.indexing;

/**
 * A slice of one source file. {@code startLine} and {@code endLine} are 1-based and inclusive;
 * {@code content} is exactly those lines joined with {@code \n} (no trailing newline).
 */
public record Chunk(String path, String language, int startLine, int endLine, String content) {

    /** Text sent to the embedding model: a small header gives the model the file context. */
    public String embeddingText() {
        return "File: " + path + "\nLanguage: " + language + "\nLines: " + startLine + "-" + endLine + "\n\n" + content;
    }
}
