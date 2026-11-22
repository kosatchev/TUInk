package dev.tuiframe.surface;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuiframe.cell.Canvas;
import dev.tuiframe.cell.CellBuffer;
import dev.tuiframe.memory.RenderMemoryBudget;
import dev.tuiframe.style.CellStyle;
import dev.tuiframe.surface.TextSurfaceInteraction;
import dev.tuiframe.surface.ReadOnlyTextSurface.Position;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReadOnlyTextSurfaceTest {
    @Test void repeatedWordLookupsReuseTheAdmittedLineIndexAndDoNotCopyTheSource() {
        String text = "x".repeat(100_000) + " cafe\u0301 tail";
        var budget = RenderMemoryBudget.bounded(16L << 20);
        try (var surface = new ReadOnlyTextSurface(1, ignored -> text, budget)) {
            var first = surface.wordAt(new Position(0, 100_004));
            assertEquals("cafe\u0301", text.substring(first.start().offset(), first.end().offset()));
            long builds = surface.metricsBuilds();
            for (int count = 0; count < 50; count++) assertEquals(first, surface.wordAt(new Position(0, 100_004)));
            assertEquals(builds, surface.metricsBuilds());
            assertSame(text, surface.text(0));
        }
        assertEquals(0, budget.usedBytes());
    }
    @Test void verticalNavigationPreservesVisualColumnAcrossShortLinesTabsAndWideGlyphs() {
        var lines = List.of("0123456789", "x", "0123456789", "界x", "abcd", "\tend");
        try (var surface = new ReadOnlyTextSurface(lines.size(), lines::get, RenderMemoryBudget.bounded(8L << 20))) {
            var first = TextSurfaceInteraction.move(surface, new TextSurfaceInteraction.Visual(0, 8), TextSurfaceInteraction.Move.DOWN, 5, -1);
            assertEquals(new TextSurfaceInteraction.Visual(1, 1), first.visual());
            var second = TextSurfaceInteraction.move(surface, first.visual(), TextSurfaceInteraction.Move.DOWN, 5, first.preferredColumn());
            assertEquals(new TextSurfaceInteraction.Visual(2, 8), second.visual());
            var wide = TextSurfaceInteraction.move(surface, surface.visualPosition(new Position(3, 1)), TextSurfaceInteraction.Move.DOWN, 5, -1);
            assertEquals(new Position(4, 2), surface.positionAt(wide.visual()));
            assertEquals(4, surface.columnAt(5, 1));
            surface.tabWidth(8); assertEquals(8, surface.columnAt(5, 1));
        }
    }
    @Test void graphemesRemainAtomicAndLongLineNavigationReusesOneMetricIndex() {
        String line = "a".repeat(100_000) + "👩‍💻e\u0301界";
        try (var surface = new ReadOnlyTextSurface(1, ignored -> line, RenderMemoryBudget.bounded(16L << 20))) {
            assertEquals(new Position(0, 100_000), surface.boundary(new Position(0, 100_002), false));
            assertEquals(new Position(0, 100_005), surface.boundary(new Position(0, 100_002), true));
            long builds = surface.metricsBuilds();
            for (int offset = 0; offset < 200; offset++) {
                var move = TextSurfaceInteraction.move(surface, new TextSurfaceInteraction.Visual(0, offset), TextSurfaceInteraction.Move.RIGHT, 1, -1);
                assertEquals(offset + 1, surface.positionAt(move.visual()).offset());
            }
            assertEquals(builds, surface.metricsBuilds());
        }
    }
    @Test void preparedVisibleSlicesAndStreamingFallbackPaintTheSameSourceCoordinates() {
        var budget = RenderMemoryBudget.bounded(8L << 20);
        try (var cached = new ReadOnlyTextSurface(1, ignored -> "\t界e\u0301 tail", budget);
             var streaming = new ReadOnlyTextSurface(1, ignored -> "\t界e\u0301 tail", RenderMemoryBudget.bounded(1))) {
            var left = new CellBuffer(1, 8); var right = new CellBuffer(1, 8);
            var style = new CellStyle(dev.tuiframe.style.CellColor.DEFAULT, dev.tuiframe.style.CellColor.DEFAULT, true, true);
            cached.paint(new Canvas(left), 0, 0, 0, 8, 4, CellStyle.DEFAULT, (a, b, base) -> a == 5 ? style : base);
            streaming.paint(new Canvas(right), 0, 0, 0, 8, 4, CellStyle.DEFAULT, (a, b, base) -> a == 5 ? style : base);
            for (int col = 0; col < 8; col++) assertEquals(left.get(0, col), right.get(0, col));
            cached.paint(new Canvas(left), 0, 0, 0, 8, 4, CellStyle.DEFAULT, null);
            assertTrue(cached.preparedHits() > 0);
            assertEquals(0, streaming.retainedBytes());
            assertEquals(cached.positionAt(new TextSurfaceInteraction.Visual(0, 5)), streaming.positionAt(new TextSurfaceInteraction.Visual(0, 5)));
        }
        assertEquals(0, budget.usedBytes());
    }
}
