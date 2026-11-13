package dev.tuink.editor.document;

import java.io.InterruptedIOException;

/** Cancellation and optional progress for detached immutable-text reads, independent of storage publication. */
public interface TextReadOperation {
    void checkCancelled() throws InterruptedIOException;

    boolean cancelled();

    /** A negative total means that the source cannot determine the total cheaply. */
    default void progress(long completed, long total) throws InterruptedIOException {
        checkCancelled();
    }
}
