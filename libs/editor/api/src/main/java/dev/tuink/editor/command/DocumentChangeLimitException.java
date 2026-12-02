package dev.tuink.editor.command;

/** A backend rejected a bulk change before mutation because its result exceeds available resources. */
public class DocumentChangeLimitException extends RuntimeException {
    private static final long serialVersionUID = 1L;
    public DocumentChangeLimitException(String message) { super(message); }
}
