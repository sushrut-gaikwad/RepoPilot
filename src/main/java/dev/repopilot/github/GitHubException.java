package dev.repopilot.github;

/** A non-2xx answer from the GitHub API. {@link #status()} is the HTTP status GitHub returned. */
public class GitHubException extends RuntimeException {

    private final int status;

    public GitHubException(int status, String message) {
        super(message);
        this.status = status;
    }

    public int status() {
        return status;
    }
}
