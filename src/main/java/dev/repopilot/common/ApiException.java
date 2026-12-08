package dev.repopilot.common;

import org.springframework.http.HttpStatus;

/** An error with an explicit HTTP status, rendered as a ProblemDetail. The message is shown to the user. */
public class ApiException extends RuntimeException {

    private final HttpStatus status;
    private final String title;

    public ApiException(HttpStatus status, String title, String message) {
        super(message);
        this.status = status;
        this.title = title;
    }

    public HttpStatus status() {
        return status;
    }

    public String title() {
        return title;
    }
}
