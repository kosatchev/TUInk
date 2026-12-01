package dev.tuink.core;

import static org.junit.jupiter.api.Assertions.*;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntFunction;
import org.junit.jupiter.api.Test;

class IndentationGuidesTest {
    @Test void viewportBeyondTheStyleSampleRetainsLiteralBoundariesAndReactsToEdits() {
        var lines = new ArrayList<>(List.of("def f():"));
        for (int i = 1; i < 350; i++) lines.add("    pass");
        lines.set(270, "    text = \"\"\""); lines.set(280, "    \"\"\"");
        var tab = IndentationSharedAnalysisTest.source("f.py", lines);
        var model = tab.model();
        assertFalse(model.prepareIndentationGuides(250, 310));
        assertEquals(4, model.indentationGuideColumns(256));
        assertEquals(0, model.indentationGuideColumns(275));
        assertEquals(4, model.indentationGuideColumns(290));
        model.deleteRange(new Position(280, 0), new Position(281, 0));
        assertFalse(model.prepareIndentationGuides(280, 310));
        assertEquals(0, model.indentationGuideColumns(290), "removing the literal closer invalidates later guide facts");
    }

    @Test void farViewportsAdvanceWithBoundedWorkAndReuseIndependentCheckpointsAfterEditing() {
        var guides = new IndentationGuides();
        var reads = new AtomicInteger();
        IntFunction<String> lines = row -> { reads.incrementAndGet(); return row == 0 ? "def f():" : "    pass"; };
        int frames = 0;
        boolean pending;
        do {
            reads.set(0);
            pending = guides.prepare(0, 0, 0, "f.py", 4, 4000, 4020, lines);
            assertTrue(reads.get() <= IndentationGuides.MAX_SCAN_LINES + 1);
            assertTrue(++frames < 10);
        } while (pending);
        assertEquals(1, guides.line(4010).indent().relation().depth());
        reads.set(0);
        assertFalse(guides.prepare(0, 1, 3990, "f.py", 4, 4000, 4020,
            row -> { reads.incrementAndGet(); return row == 3990 ? "    text = \"\"\"" : lines.apply(row); }));
        assertTrue(reads.get() < 600, "editing near a distant viewport resumes a sparse checkpoint");
        assertTrue(guides.line(4010).indent().preserve());
        assertFalse(guides.prepare(0, 1, 3990, "f.py", 4, 2000, 2020, lines));
        assertFalse(guides.line(2010).indent().preserve(), "a restored checkpoint has its own lexical state");
    }

    @Test void giantLinesStopOptionalWorkUntilAnEarlierEditMakesTheirContextReadable() {
        var guides = new IndentationGuides();
        assertFalse(guides.prepare(0, 0, 0, "f.py", 4, 300, 310,
            row -> row == 0 ? "def f():" : row == 100 ? "x".repeat(65_537) : "    pass"));
        assertNull(guides.line(300));
        assertFalse(guides.prepare(0, 1, 100, "f.py", 4, 300, 310,
            row -> row == 0 ? "def f():" : "    pass"));
        assertNotNull(guides.line(300));
    }
}
