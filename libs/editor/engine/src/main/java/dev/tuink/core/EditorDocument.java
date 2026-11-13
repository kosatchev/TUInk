package dev.tuink.core;

import dev.tuink.editor.diff.LineDiff;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.storage.StorageOperation;
import java.io.IOException;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntFunction;

/** Owns one mutable document, file state and history. Views attach their own positions and layout. */
public final class EditorDocument {
    private static final AtomicLong NEXT_ID = new AtomicLong();
    private final Thread ownerThread = Thread.currentThread();
    private final TextModel model;
    final EditorDocumentState state;
    final EditorDocumentHistory history = new EditorDocumentHistory();
    final Object preparationOwner = new Object();
    final Baselines baselines = new Baselines();
    private final List<WeakReference<EditorState>> views = new ArrayList<>();
    private boolean initialized;
    long recoveryGeneration;

    public EditorDocument(TextModel model) {
        this(model, new EditorDocumentState());
    }

    EditorDocument(TextModel model, EditorDocumentState state) {
        this.model = Objects.requireNonNull(model, "model");
        this.state = Objects.requireNonNull(state, "state");
        if (state.documentOwnerId != 0) {
            throw new IllegalArgumentException("an editor state already belongs to another document; attach a new view instead");
        }
        model.claimDocument(this);
        state.documentOwnerId = NEXT_ID.incrementAndGet();
        reflectFileMetadata();
    }

    public TextModel model() {
        return model;
    }

    /** Attaching a view never creates history or reinitializes file/savepoint baselines. */
    public TabSession attach(EditorTextLayout.Factory layoutFactory, EditorClipboard clipboard) {
        return attach(layoutFactory, clipboard, LineDiff.none());
    }

    /** Optional frontend services are view-local and never change the shared document/history. */
    public TabSession attach(EditorTextLayout.Factory layoutFactory, EditorClipboard clipboard, LineDiff lineDiff) {
        requireOwnerThread();
        Objects.requireNonNull(layoutFactory, "layoutFactory");
        Objects.requireNonNull(clipboard, "clipboard");
        Objects.requireNonNull(lineDiff, "lineDiff");
        EditorState viewState = new EditorState(state, new EditorViewState());
        EditorTextLayout layout = layoutFactory.create(model);
        EditorEngine engine = new EditorEngine(this, viewState, layout, clipboard, lineDiff);
        return new TabSession(model, viewState, layout, engine);
    }

    void requireOwnerThread() {
        if (Thread.currentThread() != ownerThread) {
            throw new IllegalStateException("Editor document mutation requires its owner thread");
        }
    }

    boolean register(EditorState viewState) {
        if (viewState.documentState() != state) {
            throw new IllegalArgumentException("view must share its document state");
        }
        views.removeIf(reference -> reference.get() == null);
        views.add(new WeakReference<>(viewState));
        boolean first = !initialized;
        initialized = true;
        return first;
    }

    /** A retired view no longer participates in document position updates. */
    void detach(EditorState viewState) {
        requireOwnerThread();
        views.removeIf(reference -> reference.get() == null || reference.get() == viewState);
        viewState.detachView();
    }

    void reflectFileMetadata() {
        state.fileEncoding = model.fileMetadata().charset();
        state.lineSeparator = model.fileMetadata().defaultLineSeparator();
    }

    /** Other views retain their position; document changes only clamp invalid UTF-16 positions. */
    void changed() {
        publishChange(prepareChange());
    }

    /** Allocates every other view's clamp result while a local command is still isolated. */
    PreparedChange prepareChange() {
        return prepareChange(model.lineCount(), model::lineText, null);
    }

    /** Prepares foreign views against unpublished text; the initiating view has its own prepared memento. */
    PreparedChange prepareChange(int lineCount, IntFunction<? extends CharSequence> lines, EditorState initiatingView) {
        views.removeIf(reference -> reference.get() == null);
        List<ViewChange> changes = new ArrayList<>();
        for (int index = 0; index < views.size(); index++) {
            EditorState view = views.get(index).get();
            if (view == null || view == initiatingView) continue;
            Position cursor = clamp(view.getCursor(), lineCount, lines);
            Position anchor = view.getSelectionAnchor() == null ? null
                : clamp(view.getSelectionAnchor(), lineCount, lines);
            if (!cursor.equals(view.getCursor()) || !Objects.equals(anchor, view.getSelectionAnchor())) {
                changes.add(new ViewChange(view, cursor, anchor));
            }
        }
        return new PreparedChange(changes);
    }

    /** Captures positions only; detached work retains no live view or document. */
    List<ViewPosition> captureViewPositions() {
        requireOwnerThread();
        views.removeIf(reference -> reference.get() == null);
        List<ViewPosition> captured = new ArrayList<>(views.size());
        for (var reference : views) {
            EditorState view = reference.get();
            if (view != null) captured.add(new ViewPosition(view.viewId(), view.getCursor(), view.getSelectionAnchor()));
        }
        return List.copyOf(captured);
    }

    boolean matchesViewPositions(List<ViewPosition> captured) {
        return matchesViewPositions(captured, null);
    }

    private boolean matchesViewPositions(List<ViewPosition> captured, EditorState initiatingView) {
        List<ViewPosition> current = captureViewPositions();
        if (current.size() != captured.size()) return false;
        for (int index = 0; index < current.size(); index++) {
            ViewPosition before = captured.get(index), now = current.get(index);
            if (now.viewId() != before.viewId()) return false;
            if ((initiatingView == null || now.viewId() != initiatingView.viewId()) && !now.equals(before)) return false;
        }
        return true;
    }

    /** Validates positions on the worker without retaining the possibly large boundary lines. */
    static List<ViewPosition> projectViewPositions(List<ViewPosition> captured, ImmutableLineSource source,
        long initiatingViewId, StorageOperation operation) throws IOException {
        List<ViewPosition> projected = new ArrayList<>(captured.size());
        for (ViewPosition view : captured) {
            operation.checkCancelled();
            if (view.viewId() == initiatingViewId) projected.add(view);
            else projected.add(new ViewPosition(view.viewId(), clampForRead(view.cursor(), source, operation),
                view.anchor() == null ? null : clampForRead(view.anchor(), source, operation)));
        }
        return List.copyOf(projected);
    }

    PreparedChange prepareProjectedChange(List<ViewPosition> captured, List<ViewPosition> projected,
        EditorState initiatingView) {
        requireOwnerThread();
        if (!matchesViewPositions(captured, initiatingView) || projected.size() != captured.size())
            throw new IllegalStateException("Attached view positions changed during detached work");
        List<ViewChange> changes = new ArrayList<>();
        int index = 0;
        for (var reference : views) {
            EditorState view = reference.get();
            if (view == null) continue;
            ViewPosition next = projected.get(index++);
            if (next.viewId() != view.viewId()) throw new IllegalStateException("Attached view identity changed");
            if (view == initiatingView) continue;
            if (!next.cursor().equals(view.getCursor()) || !Objects.equals(next.anchor(), view.getSelectionAnchor()))
                changes.add(new ViewChange(view, next.cursor(), next.anchor()));
        }
        return new PreparedChange(changes);
    }

    private static Position clampForRead(Position position, ImmutableLineSource source, StorageOperation operation)
        throws IOException {
        int line = Math.min(position.line(), source.lineCount() - 1);
        CharSequence text = source.readLine(line, operation);
        return clamp(position, source.lineCount(), ignored -> text);
    }

    record ViewPosition(long viewId, Position cursor, Position anchor) {}

    void publishChange(PreparedChange prepared) {
        recoveryGeneration++;
        reflectFileMetadata();
        for (int index = 0; index < prepared.views().size(); index++) {
            ViewChange change = prepared.views().get(index);
            change.view().setCursor(change.cursor());
            change.view().setSelectionAnchor(change.anchor());
            change.view().invalidateNavigation();
        }
    }

    record PreparedChange(List<ViewChange> views) {
        /** Projects exactly the already prepared clamp, without changing the live view. */
        EditorViewMemento projectedView(EditorState view) {
            for (int index = 0; index < views.size(); index++) {
                ViewChange change = views.get(index);
                if (change.view() == view) {
                    return new EditorViewMemento(view.viewId(), change.cursor(), view.viewport(), change.anchor());
                }
            }
            return view.viewMemento();
        }
    }
    private record ViewChange(EditorState view, Position cursor, Position anchor) {}

    private static Position clamp(Position position, int lineCount, IntFunction<? extends CharSequence> lines) {
        int line = Math.min(position.line(), lineCount - 1);
        CharSequence text = lines.apply(line);
        int column = Math.min(position.col(), text.length());
        if (column > 0 && column < text.length() && Character.isHighSurrogate(text.charAt(column - 1))
            && Character.isLowSurrogate(text.charAt(column))) {
            column--;
        }
        return new Position(line, column);
    }

    static final class Baselines {
        List<? extends CharSequence> openLines = List.of("");
        List<? extends CharSequence> savedLines = List.of("");
        long generation;
    }
}
