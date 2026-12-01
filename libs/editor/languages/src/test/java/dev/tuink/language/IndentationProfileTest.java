package dev.tuink.language;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.editor.format.IndentationPolicy;
import dev.tuink.editor.language.*;
import java.util.List;
import org.junit.jupiter.api.Test;

class IndentationProfileTest {
    @Test void syntaxDataAndUnsupportedLayoutDialectsHaveExplicitRestrictions() {
        for (String file : List.of("Makefile", "data.csv", "data.tsv", "change.patch", "old.for", "old.cob",
                "style.sass", "view.pug", "Main.hs", "Main.fs", "Main.scala", "view.tsx", "page.php", "data.xml", "page.html")) {
            var module = LanguageModules.detect(file, "#!/bin/bash");
            assertFalse(module.supportsIndentation(IndentationPolicy.TABS), file);
            assertFalse(module.indentationCapabilities().autoformat(), file);
            assertFalse(module.indentationCapabilities().restriction().isBlank(), file);
            assertTrue(module.supportsIndentation(IndentationPolicy.KEEP), file);
        }
    }

    @Test void columnsAndStructuralConversionAreIndependentCapabilities() {
        var text = LanguageModules.forFileName("notes.txt").indentationCapabilities();
        assertTrue(text.columns());
        assertFalse(text.levels());
        assertFalse(text.autoformat());
        assertTrue(LanguageModules.forFileName("style.scss").indentationCapabilities().autoformat());
        var yaml = LanguageModules.forFileName("data.yaml");
        assertTrue(yaml.supportsIndentation(IndentationPolicy.SPACES));
        assertFalse(yaml.supportsIndentation(IndentationPolicy.TABS));
        assertTrue(yaml.indentationCapabilities().semantic());
        assertEquals(8, LanguageModules.forFileName("main.py").tabColumns(4));
    }

    @Test void compatibilityLineFactsNeverInventAnUnprovedStructuralRelationship() {
        var data = new LanguageModule.LineIndent(true, true, false, null);
        assertEquals(IndentationRole.DATA, data.relation().role());
        assertFalse(data.relation().certain());
        assertEquals(-1, data.relation().depth());
    }
}
