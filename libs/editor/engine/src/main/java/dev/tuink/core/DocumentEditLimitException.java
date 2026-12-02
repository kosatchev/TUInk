package dev.tuink.core;

/** A bulk edit was rejected before mutation because its result cannot be built safely. */
public final class DocumentEditLimitException extends dev.tuink.editor.command.DocumentChangeLimitException {
    private static final long serialVersionUID = 1L;

    public DocumentEditLimitException() {
        super("Replacement result is too large for available memory. Use less text, fewer matches or a shorter replacement.");
    }
}
