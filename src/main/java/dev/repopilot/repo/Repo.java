package dev.repopilot.repo;

import java.time.Instant;

/** A row of {@code repository}: one user's index of one GitHub repo. */
public record Repo(
        long id,
        long userId,
        String owner,
        String name,
        String defaultBranch,
        String commitSha,
        RepoStatus status,
        int filesTotal,
        int filesProcessed,
        int chunksTotal,
        int chunksEmbedded,
        String error,
        Instant indexedAt) {

    public String fullName() {
        return owner + "/" + name;
    }

    /**
     * Overall progress 0-100: downloading 0-5, chunking 5-30 (by files), embedding 30-100 (by chunks).
     */
    public int progress() {
        return switch (status) {
            case QUEUED -> 0;
            case DOWNLOADING -> 2;
            case CHUNKING -> 5 + (filesTotal == 0 ? 0 : 25 * filesProcessed / filesTotal);
            case EMBEDDING -> 30 + (chunksTotal == 0 ? 0 : 70 * chunksEmbedded / chunksTotal);
            case READY -> 100;
            case FAILED -> 0;
        };
    }
}
