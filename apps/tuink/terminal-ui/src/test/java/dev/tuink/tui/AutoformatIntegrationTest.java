package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuiframe.input.KeyStroke;
import dev.tuink.tui.command.TuinkCommand;
import java.nio.file.*;
import java.util.ArrayDeque;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AutoformatIntegrationTest {
    @TempDir Path directory;
    private static final List<String> ORIGINAL = List.of("void f() {", "    if (ready) {", "       call();", "    }", "}");
    private static final List<String> FORMATTED = List.of("void f() {", "    if (ready) {", "        call();", "    }", "}");

    @Test void editMenuUsesThePredominantStepAndOneUndoWithoutSaving() throws Exception {
        try (var window = new EditorWindowFixture(directory, "f.c", false, ORIGINAL)) {
            var metadata = window.active().documentSession().document().formatSummary();
            window.command(TuinkCommand.MENU_EDIT);
            for (int i = 0; i < 20 && !selected(window, "Autoformat indentation"); i++)
                window.event(KeyStroke.of(KeyStroke.Key.ARROW_DOWN));
            assertTrue(selected(window, "Autoformat indentation"));
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(() -> !window.documentIo.busy() && window.active().tabSession().model().snapshotLines().equals(FORMATTED));
            assertEquals(metadata, window.active().documentSession().document().formatSummary());
            assertEquals(String.join("\n", ORIGINAL), Files.readString(window.document));
            window.command(TuinkCommand.EDIT_AUTOFORMAT);
            window.await(() -> !window.documentIo.busy());
            window.command(TuinkCommand.EDIT_UNDO);
            assertEquals(ORIGINAL, window.active().tabSession().model().snapshotLines());
            assertFalse(window.active().state().isDirty());
            window.command(TuinkCommand.EDIT_REDO);
            assertEquals(FORMATTED, window.active().tabSession().model().snapshotLines());
        }
    }

    @Test void escapeRevokesTheWorkerAndAnOlderResultCannotReplaceEditedText() throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(directory, "f.c", false, ORIGINAL, jobs::add)) {
            window.command(TuinkCommand.EDIT_AUTOFORMAT);
            assertTrue(window.documentIo.busy());
            window.command(TuinkCommand.UI_ESCAPE);
            while (!jobs.isEmpty()) jobs.removeFirst().run();
            window.frame();
            assertEquals(ORIGINAL, window.active().tabSession().model().snapshotLines());
            assertFalse(window.documentIo.busy());
            window.command(TuinkCommand.EDIT_AUTOFORMAT);
            window.active().tabSession().engine().insertChar('#');
            while (!jobs.isEmpty()) jobs.removeFirst().run();
            window.frame();
            assertEquals("#" + ORIGINAL.getFirst(), window.active().tabSession().model().getLine(0));
            assertEquals("       call();", window.active().tabSession().model().getLine(2));
            window.command(TuinkCommand.EDIT_UNDO);
            assertEquals(ORIGINAL, window.active().tabSession().model().snapshotLines());
        }
    }

    @Test void backgroundCompletionStaysWithTheOriginDocument() throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(directory, "f.c", false, ORIGINAL, jobs::add)) {
            var owner = window.active();
            window.command(TuinkCommand.EDIT_AUTOFORMAT);
            window.command(TuinkCommand.TAB_NEW);
            var other = window.active();
            while (!jobs.isEmpty()) jobs.removeFirst().run();
            window.frame();
            assertSame(other.documentSession(), window.active().documentSession());
            assertEquals(FORMATTED, owner.tabSession().model().snapshotLines());
            assertEquals(List.of(""), other.tabSession().model().snapshotLines());
        }
    }

    @Test void unsupportedFormatsAndReadingModeKeepTheDocument() throws Exception {
        for (boolean reading : List.of(false, true)) {
            try (var window = new EditorWindowFixture(directory, reading ? "readonly.c" : "notes.txt", reading, ORIGINAL)) {
                window.command(TuinkCommand.EDIT_AUTOFORMAT);
                window.await(() -> !window.documentIo.busy());
                assertEquals(ORIGINAL, window.active().tabSession().model().snapshotLines());
                assertFalse(window.active().state().isDirty());
            }
        }
    }

    @Test void savingAutoformatPreservesUtf16BomMixedEndingsAndTheMissingFinalNewline() throws Exception {
        try (var window = new EditorWindowFixture(directory, "f.c", false, ORIGINAL)) {
            String original = "// Привет\r\nvoid f() {\n    if (ready) {\r       call();\r\n    }\n}";
            String formatted = original.replace("       call();", "        call();");
            Files.write(window.document, utf16(original));
            window.active().tabSession().engine().open(dev.tuink.storage.jvm.JvmDocumentStorage.resource(window.document));
            window.frame();
            window.command(TuinkCommand.EDIT_AUTOFORMAT);
            window.await(() -> !window.documentIo.busy());
            assertArrayEquals(utf16(original), Files.readAllBytes(window.document));
            window.command(TuinkCommand.DOCUMENT_SAVE);
            window.await(() -> saved(window.document, utf16(formatted)));
            assertEquals(dev.tuink.editor.format.DocumentEncoding.UTF16LE_BOM,
                window.active().documentSession().document().formatSummary().encoding());
            window.command(TuinkCommand.EDIT_UNDO);
            assertEquals("       call();", window.active().tabSession().model().getLine(3));
            assertArrayEquals(utf16(formatted), Files.readAllBytes(window.document));
        }
    }

    private static byte[] utf16(String text) {
        byte[] content = text.getBytes(java.nio.charset.StandardCharsets.UTF_16LE);
        byte[] bytes = new byte[content.length + 2]; bytes[0] = (byte) 0xff; bytes[1] = (byte) 0xfe;
        System.arraycopy(content, 0, bytes, 2, content.length); return bytes;
    }
    private static boolean saved(Path file, byte[] bytes) {
        try { return java.util.Arrays.equals(bytes, Files.readAllBytes(file)); }
        catch (java.io.IOException failure) { return false; }
    }

    private static boolean selected(EditorWindowFixture window, String label) {
        for (int row = 0; row < window.height; row++) {
            String text = window.screenRow(row); int at = text.indexOf(label);
            if (at >= 0 && (text.substring(0, at).contains("›") || text.substring(0, at).contains(">"))) return true;
        }
        return false;
    }
}
