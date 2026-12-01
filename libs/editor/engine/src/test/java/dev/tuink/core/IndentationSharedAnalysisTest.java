package dev.tuink.core;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;

class IndentationSharedAnalysisTest {
    static TabSession source(String file, List<String> lines) {
        var buffer = new SimpleLineBuffer(); buffer.setLine(0, lines.getFirst());
        for (int i = 1; i < lines.size(); i++) buffer.insertLine(i, lines.get(i));
        var document = new EditorDocument(new TextModel(buffer));
        var tab = document.attach(LogicalEditorTextLayout::new, new EditorClipboard());
        tab.state().setCurrentResource(JvmDocumentStorage.resource(Path.of(file)));
        return tab;
    }
    @Test void styleStepGuidesAndTypingUseTheSameStructuralSample() {
        var tab = source("f.sh", List.of("f() {", "    local x", "    case \"$x\" in", "         one) echo one ;;",
            "        *) echo other ;;", "    esac", "    cat <<'EOF'", "       literal", "EOF", "}"));
        var model = tab.model();
        assertEquals(4, model.spaceIndentStep());
        assertEquals(IndentationStyle.SPACES, model.indentationStyle());
        assertEquals(8, model.indentationGuideColumns(3));
        assertEquals(0, model.indentationGuideColumns(7));
        var syntax = new IndentationContext(model::lineText); syntax.synchronize(0, model.revision(), 0, model.lineCount(), "f.sh");
        var typing = new IndentationDecisions(model.lineCount(), model::lineText, "f.sh", 4, TabInsertMode.AUTO,
            syntax, model::indentationSummary);
        assertEquals("    ", typing.unit(3, "         "));
    }
    @Test void bindingTextAndTabColumnsInvalidateTheSampleWithoutChangingTheDocument() {
        var tab = source("f.py", List.of("if True:", "    pass"));
        var first = tab.model().indentationSummary();
        assertSame(first, tab.model().indentationSummary());
        long revision = tab.model().revision();
        tab.state().setCurrentResource(JvmDocumentStorage.resource(Path.of("data.tsv")));
        assertNotSame(first, tab.model().indentationSummary());
        assertEquals(revision, tab.model().revision());
        assertEquals(0, tab.model().indentationGuideColumns(1));
        var second = tab.model().indentationSummary();
        tab.engine().setTabWidth(8);
        assertNotSame(second, tab.model().indentationSummary());
        tab.engine().insertChar('#');
        assertNotSame(second, tab.model().indentationSummary());
    }
}
