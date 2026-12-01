package dev.tuink.render;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.core.*;
import java.util.List;
import org.junit.jupiter.api.Test;

class RenderIndentationGuidesTest {
    @Test void wrappedAndUnwrappedViewportsKeepGuidesAfterTheFirst256Lines() {
        for (boolean wrap : List.of(false, true)) {
            var buffer = new SimpleLineBuffer(); buffer.setLine(0, "def f():");
            for (int row = 1; row < 400; row++) buffer.insertLine(row, "    pass");
            var document = new EditorDocument(new TextModel(buffer));
            var tab = document.attach(LogicalEditorTextLayout::new, new EditorClipboard());
            tab.state().setCurrentResource(dev.tuink.storage.jvm.JvmDocumentStorage.resource(java.nio.file.Path.of("f.py")));
            var builder = RenderPlanBuilder.standalone(line -> List.of(), new TerminalEditorTextLayout(tab.model()));
            builder.setIndentationGuidesEnabled(true);
            tab.state().setTopLine(300); tab.state().setCursor(new Position(300, 4));
            var plan = builder.build(tab.model(), tab.state(), 12, 80, "", "", null, null,
                null, null, null, null, wrap, false, null);
            assertEquals(4, plan.lines().getFirst().indentationColumns());
            assertFalse(builder.hasPendingSyntaxWork());
        }
    }
}
