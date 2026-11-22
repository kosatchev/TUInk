package dev.tuink.core;

import java.util.ArrayDeque;
import java.util.Deque;

/** One document history and savepoint chain, shared by every attached editing view. */
final class EditorDocumentHistory {
    final Object checkpointNamespace = new Object();
    final dev.tuink.editor.storage.DocumentCheckpoints checkpoints = new dev.tuink.editor.storage.DocumentCheckpoints();
    Deque<EditorEngine.HistoryEntry> undoStack = new ArrayDeque<>(0);
    Deque<EditorEngine.HistoryEntry> redoStack = new ArrayDeque<>(0);
    EditorEngine.EditKind lastEditKind = EditorEngine.EditKind.NONE;
    long lastEditAtNanos;
    Position lastEditCursorAfter;
    long lastEditViewId = -1;
    long nextDocumentStateId;
    long currentDocumentStateId;
    long savedDocumentStateId;
}
