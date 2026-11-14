package dev.tuink.editor.storage;

import java.io.IOException;

/** Resident decoding exceeded its captured size/heap admission; another storage strategy may fit. */
public final class DocumentLoadLimitException extends IOException {
    public DocumentLoadLimitException(String message) { super(message); }
}
