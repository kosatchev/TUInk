package dev.tuink.editor.document;

import java.io.IOException;

/**
 * Thread-confined sequential access for detached workers over one immutable line range.
 * The current character sequence is borrowed: it is valid only until the next call to
 * {@link #next()} or {@link #close()}. Consumers must finish matching before advancing;
 * retaining text requires an explicit copy. Logical lines contain neither CR nor LF.
 */
public interface TextLineCursor extends AutoCloseable {
    /** Advances to the next requested line, invalidating the previous borrowed sequence. */
    boolean next() throws IOException;

    /** Logical source line number; available only after a successful next call. */
    int lineNumber();

    /** Complete well-formed UTF-16 text of the current logical line. */
    CharSequence line();

    /** Releases only this reader's resources; it never closes its immutable source. */
    @Override void close() throws IOException;
}
