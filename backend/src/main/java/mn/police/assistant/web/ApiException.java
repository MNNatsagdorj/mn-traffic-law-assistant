package mn.police.assistant.web;

import org.springframework.http.HttpStatus;

/** A refusal the site shows as is: an HTTP status and a message in Mongolian. */
public class ApiException extends RuntimeException {

    private final HttpStatus status;

    public ApiException(HttpStatus status, String message) {
        super(message);
        this.status = status;
    }

    public HttpStatus status() { return status; }
}
