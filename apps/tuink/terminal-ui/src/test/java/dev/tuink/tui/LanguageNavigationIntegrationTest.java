package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.core.Position;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.TextInput;
import java.nio.file.*;
import java.util.ArrayDeque;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LanguageNavigationIntegrationTest {
    @TempDir Path directory;

    @Test void definitionsUseUnsavedTextAndDuplicateNamesOfferChoices() throws Exception {
        try (var window = new EditorWindowFixture(directory, "f.py", false, List.of("def f():", "  pass", "", "f()"))) {
            window.command(TuinkCommand.CURSOR_DOCUMENT_END);
            window.command(TuinkCommand.CURSOR_HOME);
            window.command(TuinkCommand.LANGUAGE_DEFINITION);
            window.frame();
            assertEquals(new Position(0, 4), window.active().state().getCursor());
            window.command(TuinkCommand.CURSOR_DOCUMENT_END);
            window.event(new dev.tuiframe.input.PasteEvent("\ndef f():\n  pass"));
            window.command(TuinkCommand.CURSOR_DOCUMENT_START);
            for (int i = 0; i < 4; i++) window.command(TuinkCommand.CURSOR_RIGHT);
            window.command(TuinkCommand.LANGUAGE_DEFINITION);
            window.frame();
            var choices = assertInstanceOf(LanguageSymbolsTab.class, window.selected());
            assertEquals(2, choices.rowCount());
            window.event(KeyStroke.of(KeyStroke.Key.ARROW_DOWN));
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            assertEquals(4, window.active().state().getCursor().line());
            assertTrue(window.active().state().isDirty());
        }
    }

    @Test void definitionsUseTheSameWholeNameAsTheLanguageSymbolList() throws Exception {
        for (String name : List.of("функция", "café", "cafe\u0301", "\uD835\uDC9C_name", "foo-bar")) {
            boolean shell = name.equals("foo-bar");
            var lines = shell ? List.of(name + "() (", "    :", ")", name)
                : List.of("def " + name + "():", "    pass", name + "()");
            try (var window = new EditorWindowFixture(directory, shell ? "f.sh" : "f.py", false, lines)) {
                window.command(TuinkCommand.CURSOR_DOCUMENT_END);
                window.command(TuinkCommand.CURSOR_HOME);
                window.command(TuinkCommand.CURSOR_RIGHT);
                window.command(TuinkCommand.LANGUAGE_DEFINITION);
                window.frame();
                assertEquals(new Position(0, shell ? 0 : 4), window.active().state().getCursor(), name);
            }
        }
    }

    @Test void pythonDefinitionsMatchNormalizedNamesAndKeepTheirSourcePositions() throws Exception {
        for (var spellings : List.of(List.of("\u212a", "K"), List.of("\uff26\uff4f\uff4f", "Foo"),
                List.of("\uD835\uDC9C_name", "A_name"), List.of("cafe\u0301", "café"))) {
            for (int direction = 0; direction < 2; direction++) {
                String declaration = spellings.get(direction), reference = spellings.get(1 - direction);
                try (var window = new EditorWindowFixture(directory, "f.py", false,
                        List.of("def " + declaration + "():", "    pass", reference + "()"))) {
                    window.command(TuinkCommand.CURSOR_DOCUMENT_END);
                    window.command(TuinkCommand.CURSOR_HOME);
                    window.command(TuinkCommand.CURSOR_RIGHT);
                    window.command(TuinkCommand.LANGUAGE_DEFINITION);
                    window.frame();
                    assertEquals(new Position(0, 4), window.active().state().getCursor(), declaration + " / " + reference);
                }
            }
        }
    }

    @Test void shellDefinitionsKeepDistinctUnicodeSpellings() throws Exception {
        try (var window = new EditorWindowFixture(directory, "f.sh", false,
                List.of("\u212a() {", "    :", "}", "K() {", "    :", "}", "K"))) {
            window.command(TuinkCommand.CURSOR_DOCUMENT_END);
            window.command(TuinkCommand.LANGUAGE_DEFINITION);
            window.frame();
            assertEquals(new Position(3, 0), window.active().state().getCursor());
        }
    }

    @Test void markdownFileAndAnchorReferencesUseTheNormalFileOpeningWorkflow() throws Exception {
        Files.writeString(directory.resolve("other.md"), "# First\n\n# Target\n");
        try (var window = new EditorWindowFixture(directory, "note.md", false, List.of("[go](other.md#target)"))) {
            window.command(TuinkCommand.LANGUAGE_REFERENCE);
            window.await(() -> window.selected() instanceof TerminalEditorApp.EditorTab tab
                && directory.resolve("other.md").equals(dev.tuink.storage.jvm.JvmDocumentStorage.pathOf(tab.state().getCurrentResource()))
                && tab.state().getCursor().line() == 2);
            assertEquals(new Position(2, 2), window.active().state().getCursor());
            window.command(TuinkCommand.LANGUAGE_SYMBOLS);
            window.frame();
            assertInstanceOf(LanguageSymbolsTab.class, window.selected());
        }
    }
    @Test void aCaretOnTheSecondLineOfALinkUsesTheWholeSourceRange() throws Exception {
        Files.writeString(directory.resolve("target.md"), "# Part\n");
        try (var window = new EditorWindowFixture(directory, "note.md", false, List.of("[go", " now](target.md#part)"))) {
            window.command(TuinkCommand.CURSOR_DOWN);
            window.command(TuinkCommand.LANGUAGE_REFERENCE);
            window.await(() -> window.active() != null && directory.resolve("target.md").equals(
                dev.tuink.storage.jvm.JvmDocumentStorage.pathOf(window.active().state().getCurrentResource()))
                && window.active().state().getCursor().equals(new Position(0, 2)));
        }
    }
    @Test void anImageInsideALinkChoosesTheReferenceAtTheActualCaret() throws Exception {
        Files.writeString(directory.resolve("inner.md"), "# Inner\n");
        Files.writeString(directory.resolve("outer.md"), "# Outer\n");
        for (int column : List.of(0, 3)) {
            String expected = column == 0 ? "outer.md" : "inner.md";
            try (var window = new EditorWindowFixture(directory, "note.md", false, List.of("[![go](inner.md)](outer.md)"))) {
                for (int at = 0; at < column; at++) window.command(TuinkCommand.CURSOR_RIGHT);
                window.command(TuinkCommand.LANGUAGE_REFERENCE);
                window.await(() -> window.active() != null && directory.resolve(expected).equals(
                    dev.tuink.storage.jvm.JvmDocumentStorage.pathOf(window.active().state().getCurrentResource())));
            }
        }
    }

    @Test void manualInputRevokesLateNavigationAndSymbolListsRejectChangedDocuments() throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(directory, "f.py", false, List.of("def f():", "  pass", "f()"), jobs::add)) {
            window.command(TuinkCommand.CURSOR_DOCUMENT_END);
            window.command(TuinkCommand.LANGUAGE_SYMBOLS);
            assertFalse(jobs.isEmpty());
            window.command(TuinkCommand.CURSOR_DOCUMENT_START);
            while (!jobs.isEmpty()) jobs.removeFirst().run();
            window.frame();
            assertInstanceOf(TerminalEditorApp.EditorTab.class, window.selected());
            assertEquals(new Position(0, 0), window.active().state().getCursor());
            window.command(TuinkCommand.LANGUAGE_SYMBOLS);
            while (!jobs.isEmpty()) jobs.removeFirst().run();
            window.frame();
            var list = assertInstanceOf(LanguageSymbolsTab.class, window.selected());
            var source = window.tabs.getFirst();
            source.tabSession().engine().insertChar('x');
            list.activate(0);
            assertSame(list, window.selected());
        }
    }

    @Test void extensionlessShebangSelectsTheSameLanguageForSourceAndNavigation() throws Exception {
        try (var window = new EditorWindowFixture(directory, "run", false, List.of("#!/bin/bash", "f() {", "  :", "}"))) {
            assertEquals(dev.tuink.editor.language.LanguageId.SHELL, window.active().uiState().contentLanguage);
            window.command(TuinkCommand.LANGUAGE_SYMBOLS);
            window.frame();
            var symbols = assertInstanceOf(LanguageSymbolsTab.class, window.selected());
            assertEquals(1, symbols.rowCount());
            assertTrue(symbols.rowLabel(0).contains("function  f"));
        }
    }

    @Test void fileReferencesReuseAnAlreadyOpenDirtyDocument() throws Exception {
        Path target = directory.resolve("other.py");
        Files.writeString(target, "def existing(): pass\n");
        try (var window = new EditorWindowFixture(directory, "note.md", false, List.of("[go](other.py)"))) {
            var original = window.active();
            window.command(TuinkCommand.LANGUAGE_REFERENCE);
            window.await(() -> window.active() != null && target.equals(dev.tuink.storage.jvm.JvmDocumentStorage.pathOf(window.active().state().getCurrentResource())));
            var document = window.active().documentSession().document();
            window.event(new TextInput("# unsaved "));
            window.command(TuinkCommand.TAB_PREVIOUS);
            assertSame(original.documentSession().document(), window.active().documentSession().document());
            window.command(TuinkCommand.LANGUAGE_REFERENCE);
            window.await(() -> window.active() != null && window.active().documentSession().document() == document);
            assertEquals(2, window.tabs.size());
            assertTrue(window.active().state().isDirty());
            assertTrue(window.active().tabSession().model().getLine(0).startsWith("# unsaved "));
            assertEquals("def existing(): pass\n", Files.readString(target));
        }
    }

    @Test void markdownAnchorsRespectBothLiveAndStandalonePreviewOpeningPreferences() throws Exception {
        for (boolean both : List.of(false, true)) {
            String name = "other-" + both + ".md";
            Files.writeString(directory.resolve(name), "# First\n\n# Target\n");
            try (var window = new EditorWindowFixture(directory, "note.md", false, List.of("[go](" + name + "#target)"))) {
                window.ui.markdownOpenBothTabsSetting = both;
                window.ui.markdownOpenInPreviewSetting = true;
                window.command(TuinkCommand.LANGUAGE_REFERENCE);
                window.await(() -> window.selected() instanceof PreviewTab && window.preview().ready()
                    && MarkdownPreviewActions.sourcePosition(window.preview().result.document(), window.preview().cursorOffset()).line() == 2);
                assertEquals(both ? 2 : 1, window.tabs.size());
            }
        }
    }

    @Test void referencesAfterReopeningPreviewSourceShowTheTargetTextAndDistantAnchor() throws Exception {
        for (boolean both : List.of(false, true)) {
            String name = "long-" + both + ".md";
            String target = "# Top\n\n" + "Paragraph\n\n".repeat(100) + "# TARGET_ANCHOR\n";
            Files.writeString(directory.resolve(name), target);
            try (var window = new EditorWindowFixture(directory, "note.md", false, List.of("[follow](" + name + "#target_anchor)"))) {
                window.captureStandalonePreview();
                window.ui.markdownOpenInPreviewSetting = true;
                window.ui.markdownOpenBothTabsSetting = both;
                window.command(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW);
                window.await(() -> window.selected() instanceof TerminalEditorApp.EditorTab);
                window.command(TuinkCommand.LANGUAGE_REFERENCE);
                window.await(() -> window.selected() instanceof PreviewTab && window.preview().ready()
                    && window.preview().result.document().projection().text().contains("TARGET_ANCHOR")
                    && MarkdownPreviewActions.sourcePosition(window.preview().result.document(), window.preview().cursorOffset()).line() == 202);
                assertTrue(window.preview().top > 0);
            }
        }
    }
}
