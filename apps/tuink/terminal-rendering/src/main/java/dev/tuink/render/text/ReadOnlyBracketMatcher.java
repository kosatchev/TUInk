package dev.tuink.render.text;

import dev.tuink.core.*;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.storage.DocumentFileMetadata;
import dev.tuink.render.RenderPlanBuilder;
import dev.tuink.render.TerminalEditorTextLayout;
import java.util.List;
import java.util.function.IntFunction;

/** A borrowed immutable projection using the editor's bounded lexical bracket matcher. */
public final class ReadOnlyBracketMatcher implements AutoCloseable {
    private Object identity;
    private int first, end;
    private TextModel model;
    private RenderPlanBuilder matcher;
    private String languageKey;

    public void bind(Object identity, int first, int end, IntFunction<String> line) {
        bind(identity, first, end, line, "", null);
    }

    public void bindFile(Object identity, int first, int end, IntFunction<String> line, String name) {
        bind(identity, first, end, line, "file:" + name,
            dev.tuink.language.LanguageModules.forFileName(name).highlighter(true));
    }

    public void bindLanguageTag(Object identity, int first, int end, IntFunction<String> line, String tag) {
        bind(identity, first, end, line, "tag:" + tag, dev.tuink.language.LanguageModules.forLanguageTag(tag));
    }

    private void bind(Object identity, int first, int end, IntFunction<String> line, String key,
                      dev.tuink.editor.highlight.SyntaxHighlighter highlighter) {
        if (this.identity == identity && this.first == first && this.end == end && java.util.Objects.equals(languageKey, key)) return;
        close();
        languageKey = key;
        this.identity = identity; this.first = first; this.end = end;
        int count = Math.max(1, end - first);
        model = new TextModel(new SimpleLineBuffer());
        model.replaceLineSource(new ImmutableLineSource() {
            @Override public int lineCount() { return count; }
            @Override public ImmutableText lineText(int index) { return ImmutableText.of(end > first ? line.apply(first + index) : ""); }
        }, DocumentFileMetadata.newDocument(count));
        matcher = RenderPlanBuilder.standalone(highlighter == null ? ignored -> List.of()
            : new dev.tuink.render.SemanticHighlighterAdapter(highlighter), new TerminalEditorTextLayout(model));
        matcher.setSyntaxHighlightingEnabled(false);
        matcher.setRainbowBracketsEnabled(false);
    }

    public Position partner(int line, int offset) {
        if (matcher == null || line < first || line >= end) return null;
        var position = matcher.matchingBracket(model, new Position(line - first, offset));
        return position == null ? null : new Position(position.line() + first, position.col());
    }
    @Override public void close() {
        if (matcher != null) matcher.setBracketMatchingEnabled(false);
        identity = null; matcher = null; model = null;
    }
}
