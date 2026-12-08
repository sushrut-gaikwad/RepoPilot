package dev.repopilot.repo;

public enum RepoStatus {
    QUEUED, DOWNLOADING, CHUNKING, EMBEDDING, READY, FAILED;

    public boolean inProgress() {
        return this != READY && this != FAILED;
    }
}
