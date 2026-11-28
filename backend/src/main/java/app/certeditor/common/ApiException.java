package app.certeditor.common;

/** An error with an HTTP status, a stable machine-readable code and an actionable message. */
public class ApiException extends RuntimeException {
    private final int status;
    private final String code;
    private final transient Object details;

    public ApiException(int status, String code, String message, Object details) {
        super(message);
        this.status = status;
        this.code = code;
        this.details = details;
    }

    public ApiException(int status, String code, String message) { this(status, code, message, null); }

    public static ApiException badRequest(String message) { return new ApiException(400, "bad_request", message); }
    public static ApiException unauthorized() { return new ApiException(401, "unauthorized", "Please sign in."); }
    public static ApiException forbidden(String message) { return new ApiException(403, "forbidden", message); }
    public static ApiException notFound(String what) { return new ApiException(404, "not_found", what + " was not found."); }
    public static ApiException conflict(String message) { return new ApiException(409, "conflict", message); }
    public static ApiException invalid(String message, Object details) { return new ApiException(422, "validation_failed", message, details); }

    public int status() { return status; }
    public String code() { return code; }
    public Object details() { return details; }
}
