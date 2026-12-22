package mn.police.assistant.web;

/**
 * The body of every error the API produces itself. {@code message} is shown
 * to the person using the site as it is, so it is in Mongolian.
 */
public record ApiError(String message) {}
