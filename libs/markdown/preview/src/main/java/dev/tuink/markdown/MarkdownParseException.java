package dev.tuink.markdown;

/** An explicit admission/processing failure, leaving the owning document untouched. */
public final class MarkdownParseException extends RuntimeException {
    public enum Reason { LIMITED, UNSUPPORTED }
    private Reason reason = Reason.LIMITED;
    public MarkdownParseException(String message) { super(message); }
    public MarkdownParseException(String message, Throwable cause) { super(message, cause); }
    public Reason reason() { return reason; }
    public static MarkdownParseException unsupported(String message) {
        var failure = new MarkdownParseException(message); failure.reason = Reason.UNSUPPORTED; return failure;
    }
}
