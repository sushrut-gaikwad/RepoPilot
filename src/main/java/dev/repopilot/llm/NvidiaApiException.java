package dev.repopilot.llm;

/** A failed NVIDIA API call. {@code status} is 0 for network errors. Never contains the API key. */
public class NvidiaApiException extends RuntimeException {

    private final int status;

    public NvidiaApiException(int status, String message) {
        super(message);
        this.status = status;
    }

    public NvidiaApiException(int status, String message, Throwable cause) {
        super(message, cause);
        this.status = status;
    }

    public int status() {
        return status;
    }

    static boolean retryable(int status) {
        return status == 0 || status == 429 || status >= 500;
    }

    static String describe(int status, String model) {
        return switch (status) {
            case 401, 403 -> "NVIDIA API rejected the API key (HTTP " + status + ")";
            case 404, 410 -> "NVIDIA model '" + model + "' is unavailable (HTTP " + status
                    + "); check GET /v1/models and set the model env var";
            case 429 -> "NVIDIA API rate limit exceeded";
            default -> "NVIDIA API returned HTTP " + status;
        };
    }
}
