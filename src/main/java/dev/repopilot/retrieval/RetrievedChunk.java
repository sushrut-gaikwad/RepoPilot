package dev.repopilot.retrieval;

import java.util.List;

import dev.repopilot.indexing.TextLines;

/** A chunk returned by retrieval. Lines are 1-based inclusive; content is exactly those lines. */
public record RetrievedChunk(long id, String path, String language, int startLine, int endLine, String content) {

    public List<String> lines() {
        return TextLines.split(content);
    }

    public boolean contains(int start, int end) {
        return start >= startLine && end <= endLine && start <= end;
    }
}
