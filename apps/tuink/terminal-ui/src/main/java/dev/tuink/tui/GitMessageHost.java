package dev.tuink.tui;

/** A workflow checks visibility of its own captured form, never whichever dialog has focus. */
interface GitMessageHost {
    void warning(String message);
    default void error(String message) { warning(message); }
    default boolean dialogVisible(GitDialogs.State owner) { return true; }
}
