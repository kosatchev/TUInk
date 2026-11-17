package dev.tuink.render;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.core.EditorState;
import dev.tuink.core.Position;
import dev.tuink.core.SimpleLineBuffer;
import dev.tuink.core.TextModel;
import dev.tuink.editor.search.SearchOptions;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class RenderPlanBuilderSearchSpanCacheTest {
    private static final Style HIGHLIGHT = Style.fg(Color.RED);

    @Test void changingOnlyTheProgressStatusReusesEveryVisibleSearchSpan() {
        TextModel model = model(java.util.Collections.nCopies(20, "a".repeat(80)));
        RenderPlanBuilder builder = builder(model);
        EditorState state = new EditorState();
        RenderPlan before = build(builder, model, state, "a", SearchOptions.DEFAULT, "Found: 100", 22, 100);
        RenderPlan after = build(builder, model, state, "a", SearchOptions.DEFAULT, "Found: 200", 22, 100);

        assertEquals(20, after.lines().size());
        for (int row = 0; row < 20; row++) {
            assertEquals(80, after.lines().get(row).spans().size());
            for (int column = 0; column < 80; column++) {
                StyleSpan current = after.lines().get(row).spans().get(column);
                assertEquals(new StyleSpan(column, column + 1, HIGHLIGHT), current);
                assertSame(before.lines().get(row).spans().get(column), current);
            }
        }
        assertEquals("Found: 200", after.bottomBarText());
        assertTrue(builder.searchWindowCacheBytes() <= 1_048_576L + 4);
    }

    @Test void horizontalWindowsKeepCrossingMatchesAndInvalidateTheirRelativeCoordinates() {
        TextModel model = model(List.of("a".repeat(100)));
        RenderPlanBuilder builder = builder(model);
        EditorState state = new EditorState();
        RenderPlan first = build(builder, model, state, "aa", SearchOptions.DEFAULT, "first", 4, 20);
        state.setLeftVisualColumn(5);
        RenderPlan moved = build(builder, model, state, "aa", SearchOptions.DEFAULT, "moved", 4, 20);
        assertEquals(new StyleSpan(0, 1, HIGHLIGHT), moved.lines().getFirst().spans().getFirst());
        assertNotSame(first.lines().getFirst().spans().getFirst(), moved.lines().getFirst().spans().getFirst());
        RenderPlan stable = build(builder, model, state, "aa", SearchOptions.DEFAULT, "stable", 4, 20);
        assertSame(moved.lines().getFirst().spans().getFirst(), stable.lines().getFirst().spans().getFirst());
    }

    @Test void queryOptionsSourceAndPaletteChangesCannotReuseStaleStyles() {
        TextModel model = model(List.of("Aa aa"));
        RenderPlanBuilder builder = builder(model);
        EditorState state = new EditorState();
        SearchOptions sensitive = new SearchOptions(false, SearchOptions.MatchMode.SUBSTRING);
        SearchOptions folded = new SearchOptions(true, SearchOptions.MatchMode.SUBSTRING);
        RenderPlan initial = build(builder, model, state, "a", folded, "first", 4, 20);
        RenderPlan options = build(builder, model, state, "a", sensitive, "options", 4, 20);
        assertEquals(4, initial.lines().getFirst().spans().size());
        assertEquals(3, options.lines().getFirst().spans().size());
        assertEquals(new StyleSpan(1, 2, HIGHLIGHT), options.lines().getFirst().spans().getFirst());
        assertNotSame(initial.lines().getFirst().spans().get(1), options.lines().getFirst().spans().getFirst());

        RenderPlan query = build(builder, model, state, "aa", sensitive, "query", 4, 20);
        assertEquals(List.of(new StyleSpan(3, 5, HIGHLIGHT)), query.lines().getFirst().spans());
        model.insertText(new Position(0, 0), "aa ");
        RenderPlan edited = build(builder, model, state, "aa", sensitive, "edit", 4, 20);
        assertEquals(List.of(new StyleSpan(0, 2, HIGHLIGHT), new StyleSpan(6, 8, HIGHLIGHT)),
            edited.lines().getFirst().spans());

        Style blue = Style.fg(Color.BLUE);
        setStyle(builder, blue);
        RenderPlan recolored = build(builder, model, state, "aa", sensitive, "palette", 4, 20);
        assertEquals(List.of(new StyleSpan(0, 2, blue), new StyleSpan(6, 8, blue)),
            recolored.lines().getFirst().spans());
        assertNotSame(edited.lines().getFirst().spans().getFirst(), recolored.lines().getFirst().spans().getFirst());
        build(builder, model, state, "", sensitive, "closed", 4, 20);
        assertEquals(0, builder.searchWindowCacheSize());
    }

    @Test void denseStylesShareTheExistingWindowBudgetAndEvictOldRows() {
        TextModel model = model(java.util.Collections.nCopies(20, "a".repeat(5000)));
        RenderPlanBuilder builder = builder(model);
        EditorState state = new EditorState();
        RenderPlan first = build(builder, model, state, "a", SearchOptions.DEFAULT, "first", 4, 4096);
        StyleSpan original = first.lines().getFirst().spans().getFirst();
        for (int row = 1; row < 20; row++) {
            state.setTopLine(row);
            RenderPlan plan = build(builder, model, state, "a", SearchOptions.DEFAULT, "Found: " + row, 4, 4096);
            assertFalse(plan.lines().getFirst().spans().isEmpty());
            assertTrue(builder.searchWindowCacheBytes() <= 1_048_576L + 4,
                "Styles must be charged to the existing scanner allowance");
        }
        assertTrue(builder.searchWindowCacheSize() < 20);
        state.setTopLine(0);
        RenderPlan returned = build(builder, model, state, "a", SearchOptions.DEFAULT, "return", 4, 4096);
        assertNotSame(original, returned.lines().getFirst().spans().getFirst());
        assertEquals(original, returned.lines().getFirst().spans().getFirst());
    }

    private static TextModel model(List<String> lines) {
        TextModel model = new TextModel(new SimpleLineBuffer());
        model.replaceLines(new ArrayList<>(lines));
        return model;
    }

    private static RenderPlanBuilder builder(TextModel model) {
        RenderPlanBuilder builder = RenderPlanBuilder.standalone(line -> List.of(), new TerminalEditorTextLayout(model));
        builder.setSyntaxHighlightingEnabled(false);
        builder.setBracketMatchingEnabled(false);
        builder.setRainbowBracketsEnabled(false);
        setStyle(builder, HIGHLIGHT);
        return builder;
    }

    private static void setStyle(RenderPlanBuilder builder, Style style) {
        builder.setDecorationStyles(Style.DEFAULT, style, Style.fg(Color.GREEN), Style.DEFAULT,
            Style.DEFAULT, Style.DEFAULT, List.of(Style.DEFAULT));
    }

    private static RenderPlan build(RenderPlanBuilder builder, TextModel model, EditorState state,
        String query, SearchOptions options, String status, int rows, int columns) {
        return builder.build(model, state, rows, columns, "top", status, query, options,
            null, null, null, null, false, false);
    }
}
