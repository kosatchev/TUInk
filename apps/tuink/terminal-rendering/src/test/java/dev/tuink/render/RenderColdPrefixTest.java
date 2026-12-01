package dev.tuink.render;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.core.EditorState;
import dev.tuink.core.Position;
import dev.tuink.core.SimpleLineBuffer;
import dev.tuink.core.TextModel;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.document.TextReadPendingException;
import dev.tuink.editor.storage.DocumentFileMetadata;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class RenderColdPrefixTest {
    private static final Style MATCH = Style.fg(Color.GREEN);
    private static final Style ERROR = Style.fg(Color.RED);
    private static final Style RAINBOW = Style.fg(Color.MAGENTA);

    @Test
    void distantResidentTailRendersWithoutPreparingAnOffscreenLexicalPrefix() {
        int tail = 999_999_999;
        AtomicInteger prefixProbes = new AtomicInteger();
        AtomicInteger pageReads = new AtomicInteger();
        ImmutableLineSource source = new ImmutableLineSource() {
            @Override public int lineCount() { return tail + 1; }
            @Override public ImmutableText lineText(int index) {
                if (index == tail) return ImmutableText.of("(tail) \"[\"");
                if (index == 0) prefixProbes.incrementAndGet();
                throw new TextReadPendingException(operation -> pageReads.incrementAndGet());
            }
        };
        TextModel model = new TextModel(new SimpleLineBuffer());
        model.replaceLineSource(source, DocumentFileMetadata.newDocument(source.lineCount()));
        RenderPlanBuilder builder = builder(model);
        EditorState state = new EditorState();
        state.setCursor(new Position(tail, 0)); state.setTopLine(tail);

        RenderPlan first = assertDoesNotThrow(() -> builder.build(model, state, 6, 80, "", ""));
        RenderPlan second = assertDoesNotThrow(() -> builder.build(model, state, 6, 80, "", ""));

        assertTrue(first.lines().getFirst().sequence().toString().startsWith("(tail)"));
        assertTrue(first.lines().getFirst().spans().isEmpty(), "unproven context must not invent bracket or quote errors");
        assertEquals(first.lines().getFirst().sequence().toString(), second.lines().getFirst().sequence().toString());
        assertEquals(1, prefixProbes.get(), "unknown prefix is remembered across unchanged frames");
        assertEquals(0, pageReads.get(), "optional decorations must not prepare pages outside the viewport");
    }

    @Test
    void aResidentProviderPrefixStillProvesExactLocalPairsAndExcludesQuotedBrackets() {
        List<String> lines = List.of("/* [ */", "({[]}) \"(\"");
        ImmutableLineSource source = new ImmutableLineSource() {
            @Override public int lineCount() { return lines.size(); }
            @Override public ImmutableText lineText(int index) { return ImmutableText.of(lines.get(index)); }
        };
        TextModel model = new TextModel(new SimpleLineBuffer());
        model.replaceLineSource(source, DocumentFileMetadata.newDocument(lines.size()));
        RenderPlanBuilder builder = builder(model);
        EditorState state = new EditorState();
        state.setCursor(new Position(1, 0)); state.setTopLine(1);

        RenderPlan plan = builder.build(model, state, 6, 80, "", "");

        assertEquals(List.of(5), plan.lines().getFirst().spans().stream()
            .filter(span -> span.style().equals(MATCH)).map(StyleSpan::start).toList());
        assertTrue(plan.lines().getFirst().spans().stream().noneMatch(span -> span.style().equals(ERROR)));
        assertTrue(plan.lines().getFirst().spans().stream().noneMatch(span -> span.start() == 8),
            "a proven quoted bracket must remain excluded from decoration");
    }

    @Test void optionalIndentationGuidesDoNotReadColdOffscreenPagesOrHideResidentText() {
        AtomicInteger pageReads = new AtomicInteger();
        ImmutableLineSource source = new ImmutableLineSource() {
            public int lineCount() { return 10_001; }
            public ImmutableText lineText(int index) {
                if (index == 10_000) return ImmutableText.of("    resident tail");
                throw new TextReadPendingException(operation -> pageReads.incrementAndGet());
            }
        };
        TextModel model = new TextModel(new SimpleLineBuffer());
        model.replaceLineSource(source, DocumentFileMetadata.newDocument(source.lineCount()));
        var builder = builder(model); builder.setIndentationGuidesEnabled(true);
        var state = new EditorState(); state.setTopLine(10_000); state.setCursor(new Position(10_000, 4));
        var plan = assertDoesNotThrow(() -> builder.build(model, state, 6, 80, "", ""));
        assertTrue(plan.lines().getFirst().sequence().toString().contains("resident tail"));
        assertEquals(0, pageReads.get());
        assertFalse(builder.hasPendingSyntaxWork());
    }

    private static RenderPlanBuilder builder(TextModel model) {
        var builder = RenderPlanBuilder.standalone(line -> List.of(), new TerminalEditorTextLayout(model));
        builder.setSyntaxHighlightingEnabled(false);
        builder.setDecorationStyles(Style.DEFAULT, Style.DEFAULT, Style.DEFAULT, MATCH, MATCH, ERROR, List.of(RAINBOW));
        return builder;
    }
}
