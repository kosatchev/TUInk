package dev.tuink.editor.storage.log;

import java.io.IOException;

/** The writer can complete this boundary by appending bytes without replacing the existing prefix. */
public final class IncompleteLogCharacterException extends IOException {
    private static final long serialVersionUID = 1L;

    public IncompleteLogCharacterException() {
        super("Log ends with an incomplete character. Retry after the writer finishes it.");
    }
}
