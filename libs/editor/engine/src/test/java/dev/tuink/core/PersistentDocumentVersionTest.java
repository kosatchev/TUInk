package dev.tuink.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.search.SearchOptions;
import dev.tuink.editor.storage.DocumentSave;
import dev.tuink.editor.storage.SaveDisposition;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class PersistentDocumentVersionTest {
    @Test
    void snapshotSaveRecoveryAndKeyboardEditsDoNotTraverseAHundredMillionLines() {
        AtomicInteger reads = new AtomicInteger();
        Fixture fixture = fixture(PersistentLineBufferTest.source(100_000_000, reads));
        reads.set(0); // Initial view attachment clamps its caret; captures below must not inspect text.
        CoreDocumentBackend backend = CoreDocumentBackend.adopt(new DocumentId("large"), fixture.view);
        DocumentSnapshot before = backend.snapshot();
        DocumentSave save = fixture.model.prepareSave(JvmDocumentStorage.resource(Path.of("not-written.txt")),
            fixture.model.fileMetadata(), SaveDisposition.CREATE_NEW);
        RecoverySnapshot.Prepared recovery = RecoverySnapshot.prepare(fixture.model, fixture.view.state());
        assertEquals(0, reads.get(), "Capture must retain roots rather than inspect original lines");

        fixture.engine.insertInput("X");
        assertEquals("XL0😀", fixture.model.getLine(0));
        assertEquals("L0😀", before.line(0));
        assertEquals("L0😀", save.source().lineText(0).toString());
        assertEquals("L0😀", recovery.materialize().lines().get(0));
        assertTrue(fixture.engine.undo());
        assertEquals("L0😀", fixture.model.getLine(0));
        assertTrue(fixture.engine.redo());
        fixture.engine.moveDocumentEnd(false);
        fixture.engine.insertNewline();
        assertEquals(100_000_001, fixture.model.lineCount());
        assertTrue(fixture.engine.undo());
        assertEquals(100_000_000, fixture.model.lineCount());
        assertTrue(reads.get() < 200, "A local command traversed untouched lines: " + reads);
    }

    @Test
    void distantBatchReplacementsRetainUntouchedRangesAndWholeVersionUndo() {
        AtomicInteger reads = new AtomicInteger();
        Fixture fixture = fixture(PersistentLineBufferTest.source(100_000_000, reads));
        List<TextReplacement> replacements = List.of(
            new TextReplacement(new Position(0, 0), new Position(0, 1), "A"),
            new TextReplacement(new Position(50_000_000, 0), new Position(50_000_000, 1), "B\nC"));
        assertTrue(fixture.engine.applyTextReplacements(replacements));
        assertEquals(100_000_001, fixture.model.lineCount());
        assertEquals("A0😀", fixture.model.getLine(0));
        assertEquals("B", fixture.model.getLine(50_000_000));
        assertEquals("C50000000😀", fixture.model.getLine(50_000_001));
        assertEquals("L99999999😀", fixture.model.getLine(100_000_000));
        assertTrue(fixture.engine.undo());
        assertEquals(100_000_000, fixture.model.lineCount());
        assertEquals("L50000000😀", fixture.model.getLine(50_000_000));
        assertTrue(fixture.engine.redo());
        assertEquals("C50000000😀", fixture.model.getLine(50_000_001));
        assertTrue(reads.get() < 100, "A distant batch materialized untouched ranges: " + reads);
    }

    @Test
    void equivalentComposedReplacementRemainsANoOpWithoutReadingTheSharedSuffix() {
        AtomicInteger reads = new AtomicInteger();
        Fixture fixture = fixture(PersistentLineBufferTest.source(100_000_000, reads));
        long revision = fixture.model.revision();
        assertFalse(fixture.engine.applyTextReplacements(List.of(
            new TextReplacement(new Position(0, 0), new Position(0, 1), ""),
            new TextReplacement(new Position(0, 1), new Position(0, 2), "L0"))));
        assertEquals(revision, fixture.model.revision());
        assertEquals("L0😀", fixture.model.getLine(0));
        assertFalse(fixture.engine.undo());
        assertTrue(reads.get() < 100, "No-op detection traversed unchanged source lines: " + reads);
    }

    @Test
    void replaceAllPreservesVersionUndoAndUnmatchedOriginalRanges() {
        AtomicInteger reads = new AtomicInteger();
        Fixture fixture = fixture(PersistentLineBufferTest.source(100, reads));
        assertEquals(11, fixture.engine.replaceAll("L1", "changed\nline", SearchOptions.DEFAULT));
        assertEquals(111, fixture.model.lineCount());
        assertEquals("changed", fixture.model.getLine(1));
        assertEquals("line😀", fixture.model.getLine(2));
        assertTrue(fixture.engine.undo());
        assertEquals(100, fixture.model.lineCount());
        assertEquals("L19😀", fixture.model.getLine(19));
        assertTrue(fixture.engine.redo());
        assertEquals(111, fixture.model.lineCount());
    }

    private static Fixture fixture(ImmutableLineSource source) {
        TextModel model = new TextModel(new PersistentLineBuffer(source));
        EditorDocument document = new EditorDocument(model);
        TabSession view = document.attach(LogicalEditorTextLayout::new, new EditorClipboard());
        EditorEngine engine = view.engine();
        engine.setGutterDiffMode(GutterDiffMode.DISABLED);
        engine.setAutoIndentEnabled(false);
        engine.setAutoPairsEnabled(false);
        engine.setAutoListEnabled(false);
        return new Fixture(model, view, engine);
    }

    private record Fixture(TextModel model, TabSession view, EditorEngine engine) {}
}
