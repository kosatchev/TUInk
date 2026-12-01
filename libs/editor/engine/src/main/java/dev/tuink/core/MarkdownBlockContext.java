package dev.tuink.core;

import java.util.function.IntFunction;

/** Compatibility adapter. Markdown grammar and checkpoints belong to the language module. */
final class MarkdownBlockContext extends dev.tuink.language.MarkdownBlockContext {
    MarkdownBlockContext(IntFunction<? extends CharSequence> lines) { super(lines); }
}
