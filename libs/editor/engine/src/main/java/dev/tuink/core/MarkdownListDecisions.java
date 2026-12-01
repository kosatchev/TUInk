package dev.tuink.core;

import java.util.function.IntFunction;
import java.util.function.IntPredicate;
import dev.tuink.editor.document.TextPosition;

/** Adapts immutable language edits to the core mutation value. */
final class MarkdownListDecisions {
    private final dev.tuink.language.MarkdownListRules rules;
    MarkdownListDecisions(IntFunction<? extends CharSequence> lines, IntPredicate allowsListAssist) {
        rules = new dev.tuink.language.MarkdownListRules(lines, allowsListAssist);
    }
    TextReplacement termination(Position cursor) {
        var edit = rules.termination(new TextPosition(cursor.line(), cursor.col()));
        return edit == null ? null : new TextReplacement(
            new Position(edit.range().start().line(), edit.range().start().utf16Offset()),
            new Position(edit.range().end().line(), edit.range().end().utf16Offset()), edit.replacement());
    }
    String continuation(int row, CharSequence prefix) { return rules.continuation(row, prefix); }
}
