package dev.repopilot.indexing;

/** 1-based inclusive line range. */
public record LineRange(int start, int end) {

    public LineRange {
        if (start < 1 || end < start) {
            throw new IllegalArgumentException("Invalid range " + start + "-" + end);
        }
    }

    public int length() {
        return end - start + 1;
    }
}
