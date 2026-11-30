package dev.tuiframe.widget;

import dev.tuiframe.text.UiSymbols;
import dev.tuiframe.cell.CellText;
import dev.tuiframe.cell.Canvas;
import dev.tuiframe.geometry.Point;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.geometry.Size;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.PasteEvent;
import dev.tuiframe.input.PointerEvent;
import dev.tuiframe.input.ClickTracker;
import dev.tuiframe.surface.WordSelection;
import dev.tuiframe.surface.TextSurfaceGeometry.Atom;
import dev.tuiframe.input.TextInput;
import dev.tuiframe.input.TuiInputEvent;
import dev.tuiframe.style.CellStyle;
import dev.tuiframe.text.TerminalText;
import java.util.Objects;
import java.util.Optional;
import java.util.function.LongSupplier;

/**
 * Reusable single-line text input buffer and interactive TUI widget.
 *
 * <p>The field owns its value, grapheme-boundary cursor and selection. Focus,
 * submission policy, validation, and application commands remain external.
 * The {@link #insert(String)} and {@link #set(String)} methods
 * accept trusted application text unchanged, including tabs and controls.
 * Raw {@link TextInput} is printable by contract, while raw paste is
 * normalized to safe single-line content before insertion. {@link PastePolicy}
 * controls whether pasted tabs are retained.</p>
 *
 * <p>The placement implements {@link PlacedPointerCapture}: apply its capture
 * effects through {@link PointerCaptureManager}, which delivers drag/release
 * beyond hit bounds and ends gestures at lifecycle boundaries. The field owns
 * selection and viewport data; the manager retains only its stable identity. Cancelling
 * capture preserves the visible text window; changes to the value, caret or
 * selection resume the normal caret-following layout.</p>
 */
public final class TextField implements InteractiveWidget<TextField.Action> {
    /** Tab handling for both clipboard and raw paste; ordinary spaces are retained unchanged. */
    public enum PastePolicy {
        /** Treat tabs like line breaks when joining pasted content into one line. */
        NORMALIZE_TABS,
        /** Retain every tab, including leading, repeated and trailing tabs. */
        PRESERVE_TABS
    }

    private static final int TAB_WIDTH = 4;
    private static final TerminalText.Metrics EMPTY_METRICS = TerminalText.metrics("", TAB_WIDTH);
    private static final InteractionResult<Action> VALUE_CHANGED_RESULT =
        InteractionResult.output(Action.VALUE_CHANGED);
    private static final InteractionResult<Action> SUBMITTED_RESULT =
        InteractionResult.output(Action.SUBMITTED);
    private static final InteractionResult<Action> INPUT_REJECTED_RESULT =
        InteractionResult.output(Action.INPUT_REJECTED);
    private static final InteractionResult<Action> FOCUS_SELF_RESULT =
        InteractionResult.focus(FocusRequest.SELF);

    private String value = "";
    private String placeholder = "";
    private boolean secret;
    /** Masks painted cells and excludes the selection from clipboard export. */
    public TextField secret(boolean value){secret=value;return this;}
    public boolean secret(){return secret;}
    /** Presentation-only hint; it never participates in editing, selection or submission. */
    public TextField placeholder(String text) {
        placeholder = dev.tuiframe.text.TerminalPlainText.singleLine(Objects.requireNonNull(text));
        return this;
    }
    private final PastePolicy pastePolicy;
    private final LongSupplier allocationBudget;
    private final boolean heapBudget;
    private int cursor;
    private int selectionAnchor = -1;
    private boolean mouseSelecting;
    private final ClickTracker<Integer> clicks = new ClickTracker<>((first, second) -> Math.abs((long) first - second) <= 1);
    private final WordSelection<Integer> wordSelection = new WordSelection<>(Integer::compare);
    private Rect mouseViewportBounds;
    private int mouseViewportLeft;
    private TerminalText.Metrics cachedMetrics = EMPTY_METRICS;
    private boolean collectAfterRejectedPreparation;

    /** Creates a field that normalizes pasted tabs with the existing single-line policy. */
    public TextField() {
        this(PastePolicy.NORMALIZE_TABS);
    }

    /**
     * Creates a field with the given tab paste policy. In both policies, internal CR/LF runs
     * join content with one space, leading/trailing CR/LF runs are omitted, and other ISO
     * controls are filtered. A preserved tab counts as content when joining lines.
     * Trusted {@link #set(String)}, {@link #insert(String)} and printable {@link TextInput}
     * retain their existing behavior.
     */
    public TextField(PastePolicy pastePolicy) {
        this(pastePolicy, TextField::currentAllocationBudget, true);
    }

    TextField(PastePolicy pastePolicy, LongSupplier allocationBudget) {
        this(pastePolicy, allocationBudget, false);
    }

    private TextField(PastePolicy pastePolicy, LongSupplier allocationBudget, boolean heapBudget) {
        this.pastePolicy = Objects.requireNonNull(pastePolicy, "pastePolicy");
        this.allocationBudget = Objects.requireNonNull(allocationBudget, "allocationBudget");
        this.heapBudget = heapBudget;
    }

    /** Returns whether the edit was accepted; a memory rejection leaves the field unchanged. */
    public boolean insert(String text) {
        return insertValue(text) != EditResult.REJECTED;
    }

    /** Inserts clipboard text at the caret using the same single-line policy as raw paste. */
    public boolean paste(String text) {
        return pasteValue(text) != EditResult.REJECTED;
    }

    public void backspace() {
        backspaceValue();
    }

    public void deleteForward() {
        deleteForwardValue();
    }

    public void moveLeft() {
        moveLeftValue();
    }

    public void moveRight() {
        moveRightValue();
    }

    public void moveHome() {
        moveHomeValue();
    }

    public void moveEnd() {
        moveEndValue();
    }

    public void clear() {
        cancelMouseSelection();
        value = "";
        cachedMetrics = EMPTY_METRICS;
        mouseViewportBounds = null;
        cursor = 0;
        selectionAnchor = -1;
    }

    /**
     * Replaces the complete trusted value without normalizing controls. Returns false if
     * preparation cannot fit in memory; text, caret, selection and viewport then stay unchanged.
     */
    public boolean set(String text) {
        String next = text == null ? "" : text;
        if (!value.equals(next)) {
            if (replaceValue(0, value.length(), next, next.length()) == EditResult.REJECTED) {
                return false;
            }
        }
        cancelMouseSelection();
        updateCursor(value.length(), -1);
        return true;
    }

    public boolean isEmpty() {
        return value.isEmpty();
    }

    public int length() {
        return value.length();
    }

    /** Returns the cursor as a UTF-16 offset on an extended-grapheme boundary. */
    public int cursor() {
        return cursor;
    }

    public boolean hasSelection() {
        return selectionAnchor >= 0 && selectionAnchor != cursor;
    }

    public int selectionStart() {
        return hasSelection() ? Math.min(selectionAnchor, cursor) : cursor;
    }

    public int selectionEnd() {
        return hasSelection() ? Math.max(selectionAnchor, cursor) : cursor;
    }

    public String selectedText() {
        return secret?"":text().substring(selectionStart(), selectionEnd());
    }

    public void selectAll() {
        cancelMouseSelection();
        updateCursor(value.length(), 0);
    }

    /** Removes the selection at the active caret without moving its retained text viewport. */
    public void collapseSelection() {
        cancelMouseSelection();
        selectionAnchor = -1;
    }

    public boolean mouseSelecting() {
        return mouseSelecting;
    }

    /** Cancels pointer capture without moving the caret, selection or visible text window. */
    public void cancelMouseSelection() {
        mouseSelecting = false;
        clicks.cancel(); wordSelection.clear();
    }

    /** Captured pointer events must reach the field before ordinary hit testing. */
    public boolean captures(PointerEvent pointer) {
        Objects.requireNonNull(pointer, "pointer");
        return mouseSelecting && (pointer.kind() == PointerEvent.Kind.RELEASE
            || pointer.kind() == PointerEvent.Kind.DRAG && pointer.button() == PointerEvent.Button.LEFT);
    }

    /** Caret and editing keys stay with a focused field even for unsupported modifiers. */
    public static boolean ownsEditingKey(KeyStroke stroke) {
        Objects.requireNonNull(stroke, "stroke");
        return switch (stroke.key()) {
            case ARROW_LEFT, ARROW_RIGHT, ARROW_UP, ARROW_DOWN, HOME, END, BACKSPACE, DELETE -> true;
            case A -> stroke.has(KeyStroke.Modifier.CTRL);
            case B, F -> stroke.has(KeyStroke.Modifier.ALT);
            case PAGE_UP, PAGE_DOWN -> stroke.has(KeyStroke.Modifier.SHIFT);
            default -> false;
        };
    }

    public boolean deleteSelection() {
        return deleteSelectionValue() == EditResult.CHANGED;
    }

    /** Moves the field caret without crossing an extended grapheme boundary. */
    public void navigate(KeyStroke.Key key, boolean byWord, boolean selecting) {
        cancelMouseSelection();
        int target = switch (key) {
            case ARROW_LEFT -> !selecting && hasSelection() ? selectionStart()
                : byWord ? previousWord() : metrics().previousBoundary(cursor);
            case ARROW_RIGHT -> !selecting && hasSelection() ? selectionEnd()
                : byWord ? nextWord() : metrics().nextBoundary(cursor);
            case HOME -> 0;
            case END -> value.length();
            default -> cursor;
        };
        moveCursor(target, selecting);
    }

    /** Composition port for multiline controls; offsets are clamped to grapheme boundaries. */
    public void selection(int anchor, int caret) {
        cancelMouseSelection();
        updateCursor(metrics().floorBoundary(Math.max(0, Math.min(length(), caret))),
            anchor < 0 ? -1 : metrics().floorBoundary(Math.max(0, Math.min(length(), anchor))));
    }

    public int cursorCellColumn() {
        return metrics().visualColumnAt(cursor);
    }

    public int displayWidth() {
        return metrics().visualWidth();
    }

    public String text() {
        return metrics().text();
    }

    @Override
    public Size measure(Size available) {
        Objects.requireNonNull(available, "available");
        long desiredWidth = Math.max(1L, (long) metrics().visualWidth() + 1L);
        return new Size(
            (int) Math.min(available.width(), Math.min(Integer.MAX_VALUE, desiredWidth)),
            Math.min(1, available.height())
        );
    }

    @Override
    public Placement layout(Rect bounds) {
        Objects.requireNonNull(bounds, "bounds");
        if (mouseViewportBounds != null && !mouseViewportBounds.equals(bounds)) {
            cancelMouseSelection();
            mouseViewportBounds = null;
        }
        return new Placement(
            this,
            bounds,
            metrics(),
            cursor,
            selectionStart(),
            selectionEnd()
        );
    }

    /** Application-independent effects produced by raw field interaction. */
    public enum Action {
        VALUE_CHANGED,
        SUBMITTED,
        INPUT_REJECTED
    }

    private enum EditResult { UNCHANGED, CHANGED, REJECTED }

    private EditResult insertValue(String text) {
        return insertValue(text, new Admission());
    }

    private EditResult insertValue(String text, Admission admission) {
        if (text == null || text.isEmpty()) {
            return EditResult.UNCHANGED;
        }
        int insertionOffset = metrics().floorBoundary(cursor);
        int end = insertionOffset;
        if (hasSelection()) {
            insertionOffset = selectionStart();
            end = selectionEnd();
        }
        return replaceValue(insertionOffset, end, text, (long) insertionOffset + text.length(), admission);
    }

    private EditResult pasteValue(String text) {
        if (text == null || text.isEmpty()) return EditResult.UNCHANGED;
        Admission admission = new Admission();
        try {
            // Normalization can require a builder and its finished UTF-16 string.
            // Admit those copies before entering the normalizer as well.
            if (!alreadySingleLine(text, pastePolicy)
                && !admission.fits(6L * text.length() + 16_384)) {
                return admission.rejected();
            }
            return insertValue(normalizeSingleLinePaste(text, pastePolicy), admission);
        } catch (OutOfMemoryError exhausted) {
            return admission.rejected();
        }
    }

    private EditResult deleteSelectionValue() {
        return hasSelection() ? replaceValue(selectionStart(), selectionEnd(), "", selectionStart())
            : EditResult.UNCHANGED;
    }

    private EditResult backspaceValue() {
        if (hasSelection()) return deleteSelectionValue();
        if (cursor <= 0) {
            return EditResult.UNCHANGED;
        }
        TerminalText.Metrics before = metrics();
        int end = before.ceilBoundary(cursor);
        int start = before.previousBoundary(end);
        if (start >= end) {
            return EditResult.UNCHANGED;
        }
        return replaceValue(start, end, "", start);
    }

    private EditResult deleteForwardValue() {
        if (hasSelection()) return deleteSelectionValue();
        if (cursor >= value.length()) {
            return EditResult.UNCHANGED;
        }
        TerminalText.Metrics before = metrics();
        int start = before.floorBoundary(cursor);
        int end = before.nextBoundary(start);
        if (start >= end) {
            return EditResult.UNCHANGED;
        }
        return replaceValue(start, end, "", start);
    }

    /** Builds every allocation while the published field still describes the old value. */
    private EditResult replaceValue(int start, int end, String insertion, long tentativeCursor) {
        return replaceValue(start, end, insertion, tentativeCursor, new Admission());
    }

    private EditResult replaceValue(int start, int end, String insertion, long tentativeCursor, Admission admission) {
        long length = (long) value.length() - (end - start) + insertion.length();
        if (length > (Integer.MAX_VALUE - 8L) / 2) return EditResult.REJECTED;
        try {
            boolean wholeValue = start == 0 && end == value.length();
            boolean compactCandidate = !wholeValue && isAscii(value) && isAscii(insertion);
            // ASCII stays Latin-1 in a compact StringBuilder and its finished String.
            // Unicode needs UTF-16 source/output arrays and attempted Latin-1 compression.
            if (!wholeValue && !admission.fits((compactCandidate ? 2L : 5L) * length + 16_384)) {
                return admission.rejected();
            }
            String next;
            if (wholeValue) {
                next = insertion;
            } else if (compactCandidate) {
                next = new StringBuilder((int) length).append(value, 0, start).append(insertion)
                    .append(value, end, value.length()).toString();
            } else {
                // A char array avoids the extra Latin-1 buffer allocated when a
                // StringBuilder widens after receiving a Unicode suffix.
                char[] preparedText = new char[(int) length];
                value.getChars(0, start, preparedText, 0);
                insertion.getChars(0, insertion.length(), preparedText, start);
                value.getChars(end, value.length(), preparedText, start + insertion.length());
                next = new String(preparedText);
            }
            TerminalText.Metrics prepared = EMPTY_METRICS;
            if (!next.isEmpty()) {
                if (!admission.fits(TerminalText.estimatedMetricsBytes(next, TAB_WIDTH) + 16_384)) {
                    return admission.rejected();
                }
                prepared = TerminalText.metrics(next, TAB_WIDTH);
            }
            int nextCursor = prepared.ceilBoundary((int) tentativeCursor);
            // No allocations or externally visible intermediate edits after this point.
            value = next;
            cachedMetrics = prepared;
            cursor = nextCursor;
            selectionAnchor = -1;
            cancelMouseSelection();
            mouseViewportBounds = null;
            return EditResult.CHANGED;
        } catch (OutOfMemoryError exhausted) {
            // Admission is conservative; a concurrent allocation may still exhaust the
            // heap. Preparation has not changed text, caret, selection or viewport.
            return admission.rejected();
        }
    }

    private final class Admission {
        private boolean collected;
        private boolean largeOperation;

        private boolean fits(long bytes) {
            largeOperation |= bytes >= 1_048_576;
            if (bytes <= Math.max(0, allocationBudget.getAsLong())) return true;
            if (heapBudget && (largeOperation || collectAfterRejectedPreparation) && !collected) {
                collected = true;
                collectAfterRejectedPreparation = false;
                // Runtime's used heap includes unreachable strings/indices from prior
                // prepared edits. Allocation normally collects those itself; admission
                // happens earlier, so allow one collection during preparation before
                // refusing a large edit. Injected budgets never trigger collection.
                System.gc();
                return bytes <= Math.max(0, allocationBudget.getAsLong());
            }
            return false;
        }

        private EditResult rejected() {
            // A failed large preparation leaves temporary arrays unreachable only
            // after it returns. Let the next refused operation reclaim them once,
            // even if the user cleared the field and is now typing a small value.
            if (heapBudget && largeOperation) collectAfterRejectedPreparation = true;
            return EditResult.REJECTED;
        }
    }

    private static long currentAllocationBudget() {
        Runtime runtime = Runtime.getRuntime();
        long available = Math.max(0, runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory()));
        long reserve = Math.max(1_048_576, Math.min(8_388_608, runtime.maxMemory() / 16));
        return Math.max(0, available - reserve);
    }

    private static boolean isAscii(String text) {
        for (int offset = 0; offset < text.length(); offset++) {
            if (text.charAt(offset) > 0x7F) return false;
        }
        return true;
    }

    private boolean moveLeftValue() {
        int before = cursor;
        boolean selected = hasSelection();
        navigate(KeyStroke.Key.ARROW_LEFT, false, false);
        return cursor != before || selected;
    }

    private boolean moveRightValue() {
        int before = cursor;
        boolean selected = hasSelection();
        navigate(KeyStroke.Key.ARROW_RIGHT, false, false);
        return cursor != before || selected;
    }

    private boolean moveHomeValue() {
        cancelMouseSelection();
        boolean changed = cursor != 0;
        moveCursor(0, false);
        return changed;
    }

    private boolean moveEndValue() {
        cancelMouseSelection();
        int end = value.length();
        boolean changed = cursor != end;
        moveCursor(end, false);
        return changed;
    }

    private void moveToVisualColumn(int visualColumn, boolean selecting) {
        moveCursor(metrics().offsetForVisualColumn(
            Math.max(0, visualColumn),
            TerminalText.Bias.NEAREST
        ), selecting);
    }

    private void moveCursor(int target, boolean selecting) {
        int anchor = selecting ? selectionAnchor < 0 ? cursor : selectionAnchor : -1;
        updateCursor(target, anchor);
    }

    private void updateCursor(int target, int anchor) {
        int start = anchor < 0 ? target : Math.min(anchor, target);
        int end = anchor < 0 ? target : Math.max(anchor, target);
        if (cursor != target || selectionStart() != start || selectionEnd() != end) {
            mouseViewportBounds = null;
        }
        cursor = target;
        selectionAnchor = anchor;
    }

    private int previousWord() {
        TerminalText.Metrics text = metrics();
        int offset = cursor;
        while (offset > 0 && wordClass(text.previousBoundary(offset)) == 0) {
            offset = text.previousBoundary(offset);
        }
        if (offset > 0) {
            int kind = wordClass(text.previousBoundary(offset));
            do {
                offset = text.previousBoundary(offset);
            } while (offset > 0 && wordClass(text.previousBoundary(offset)) == kind);
        }
        return offset;
    }

    private int nextWord() {
        TerminalText.Metrics text = metrics();
        int offset = cursor;
        if (offset < value.length()) {
            int kind = wordClass(offset);
            do {
                offset = text.nextBoundary(offset);
            } while (offset < value.length() && wordClass(offset) == kind);
        }
        while (offset < value.length() && wordClass(offset) == 0) {
            offset = text.nextBoundary(offset);
        }
        return offset;
    }

    private int wordClass(int offset) {
        return TerminalText.wordGroup(value, offset, metrics().nextBoundary(offset));
    }

    private Atom<Integer> wordAt(int offset) {
        var word = TerminalText.wordAt(metrics(), offset);
        return new Atom<>(word.start(), word.end());
    }

    private EditResult deleteWord(boolean backwards) {
        if (hasSelection()) return deleteSelectionValue();
        int next = backwards ? previousWord() : nextWord();
        return next == cursor ? EditResult.UNCHANGED
            : replaceValue(Math.min(cursor, next), Math.max(cursor, next), "", Math.min(cursor, next));
    }

    private TerminalText.Metrics metrics() {
        return cachedMetrics;
    }

    private static boolean alreadySingleLine(String text, PastePolicy pastePolicy) {
        for (int offset = 0; offset < text.length(); offset++) {
            char ch = text.charAt(offset);
            if (Character.isISOControl(ch) && (ch != '\t' || pastePolicy != PastePolicy.PRESERVE_TABS)) {
                return false;
            }
        }
        return true;
    }

    private static String normalizeSingleLinePaste(String text, PastePolicy pastePolicy) {
        if (text == null || text.isEmpty()) {
            return "";
        }
        if (alreadySingleLine(text, pastePolicy)) return text;
        StringBuilder normalized = new StringBuilder(text.length());
        boolean separatorPending = false;
        for (int offset = 0; offset < text.length();) {
            int codePoint = text.codePointAt(offset);
            offset += Character.charCount(codePoint);
            if (codePoint == '\r' || codePoint == '\n'
                || codePoint == '\t' && pastePolicy == PastePolicy.NORMALIZE_TABS) {
                separatorPending = !normalized.isEmpty();
                continue;
            }
            if (Character.isISOControl(codePoint) && codePoint != '\t') {
                continue;
            }
            if (separatorPending) {
                normalized.append(' ');
                separatorPending = false;
            }
            normalized.appendCodePoint(codePoint);
        }
        return normalized.toString();
    }

    /**
     * Immutable geometry and paint snapshot for one frame.
     *
     * <p>Handling an edit mutates the owning field and makes this snapshot
     * stale; applications must layout the field again before the next paint or
     * cursor query.</p>
     */
    public static final class Placement
        implements PlacedPointerCapture<Action>, PlacedCursorSource {
        private final TextField owner;
        private final Rect bounds;
        private final String visibleText;
        private final String placeholder;
        private final int viewportLeft;
        private final int cursorColumn;
        private final int selectionLeft;
        private final int selectionRight;

        private Placement(
            TextField owner,
            Rect bounds,
            TerminalText.Metrics metrics,
            int cursorOffset,
            int selectionStart,
            int selectionEnd
        ) {
            this.owner = Objects.requireNonNull(owner, "owner");
            this.bounds = Objects.requireNonNull(bounds, "bounds");
            this.placeholder = owner.value.isEmpty() ? owner.placeholder : "";
            Objects.requireNonNull(metrics, "metrics");
            if (bounds.isEmpty()) {
                visibleText = "";
                viewportLeft = 0;
                cursorColumn = 0;
                selectionLeft = 0;
                selectionRight = 0;
                return;
            }

            int cursorVisual = metrics.visualColumnAt(cursorOffset);
            int cursorCapacity = Math.max(0, bounds.width() - 1);
            int tailLeft = Math.max(0, metrics.visualWidth() - cursorCapacity);
            int requestedLeft;
            if (bounds.equals(owner.mouseViewportBounds)) {
                requestedLeft = owner.mouseViewportLeft;
            } else if (cursorCapacity == 0) {
                requestedLeft = cursorVisual;
            } else if (cursorVisual >= tailLeft) {
                requestedLeft = tailLeft;
            } else {
                // Keyboard navigation uses deterministic pages. Mouse interaction
                // retains the visible window so a click does not move its text.
                requestedLeft = (cursorVisual / cursorCapacity) * cursorCapacity;
            }
            int startOffset = metrics.offsetForVisualColumn(
                requestedLeft,
                TerminalText.Bias.CEIL
            );
            viewportLeft = metrics.visualColumnAt(startOffset);
            cursorColumn = Math.max(
                0,
                Math.min(bounds.width() - 1, cursorVisual - viewportLeft)
            );
            visibleText = CellText.clipIndexed(metrics, viewportLeft, bounds.width());
            selectionLeft = Math.max(0, metrics.visualColumnAt(selectionStart) - viewportLeft);
            selectionRight = Math.min(bounds.width(), metrics.visualColumnAt(selectionEnd) - viewportLeft);
        }

        @Override
        public Rect bounds() {
            return bounds;
        }

        @Override
        public void paint(Canvas canvas, Theme theme, WidgetState state) {
            Objects.requireNonNull(canvas, "canvas");
            Objects.requireNonNull(theme, "theme");
            Objects.requireNonNull(state, "state");
            if (bounds.isEmpty()) {
                return;
            }
            CellStyle style = ControlStyles.input(theme, state);
            int mark = canvas.save();
            try {
                if (!canvas.clip(bounds)) {
                    return;
                }
                canvas.fill(bounds, style);
                String displayed=owner.secret?UiSymbols.cell('•').repeat(CellText.width(visibleText)):visibleText;
                CellText.draw(canvas, bounds.x(), bounds.y(), displayed, style);
                if (!placeholder.isEmpty())
                    CellText.drawClipped(canvas, bounds.x(), bounds.y(), placeholder, ControlStyles.placeholder(theme, state), bounds.width());
                if (state.enabled() && selectionRight > selectionLeft) {
                    CellStyle fallback = style.inverted().emphasis(style.bold(), true);
                    CellStyle selected = theme.resolveStyle(WidgetThemeKeys.TEXT_FIELD_SELECTION, fallback);
                    if (canvas.clip(new Rect(bounds.x() + selectionLeft, bounds.y(),
                        selectionRight - selectionLeft, 1))) {
                        canvas.fill(bounds, selected);
                        CellText.draw(canvas, bounds.x(), bounds.y(), displayed, selected);
                    }
                }
            } finally {
                canvas.restore(mark);
            }
        }

        @Override
        public boolean pointerCaptureActive() {
            return owner.mouseSelecting();
        }

        @Override
        public InteractionResult<Action> cancelPointerCapture(PointerCaptureCancellation reason) {
            Objects.requireNonNull(reason, "reason");
            owner.cancelMouseSelection();
            return InteractionResult.<Action>handled().withPointerCapture(PointerCaptureRequest.RELEASE);
        }

        @Override
        public InteractionResult<Action> handle(TuiInputEvent event, FocusContext context) {
            Objects.requireNonNull(event, "event");
            Objects.requireNonNull(context, "context");
            if (!context.enabled()
                || !InteractionVisibility.FULL_BOUNDS.allows(bounds, context.space().parentClip())) {
                owner.cancelMouseSelection();
                return InteractionResult.ignored();
            }
            if (event instanceof PointerEvent pointer) {
                return handlePointer(pointer, context);
            }
            owner.cancelMouseSelection();
            if (!context.focused()) {
                return InteractionResult.ignored();
            }
            if (event instanceof TextInput text) {
                return editResult(owner.insertValue(text.text()));
            }
            if (event instanceof PasteEvent paste) {
                if (paste.truncated()) {
                    return INPUT_REJECTED_RESULT;
                }
                return editResult(owner.pasteValue(paste.text()));
            }
            if (!(event instanceof KeyStroke stroke)) {
                return InteractionResult.ignored();
            }
            boolean shift = stroke.has(KeyStroke.Modifier.SHIFT);
            boolean ctrl = stroke.has(KeyStroke.Modifier.CTRL);
            boolean localModifiers = !stroke.has(KeyStroke.Modifier.ALT)
                && !stroke.has(KeyStroke.Modifier.SUPER);
            if (stroke.has(KeyStroke.Modifier.ALT) && !ctrl && !stroke.has(KeyStroke.Modifier.SUPER)
                && (stroke.key() == KeyStroke.Key.B || stroke.key() == KeyStroke.Key.F)) {
                owner.navigate(stroke.key() == KeyStroke.Key.B ? KeyStroke.Key.ARROW_LEFT
                    : KeyStroke.Key.ARROW_RIGHT, true, shift);
                return InteractionResult.handled();
            }
            if (localModifiers && ctrl && !shift && stroke.key() == KeyStroke.Key.A) {
                owner.selectAll();
                return InteractionResult.handled();
            }
            if (localModifiers && switch (stroke.key()) {
                case ARROW_LEFT, ARROW_RIGHT, HOME, END -> true;
                default -> false;
            }) {
                owner.navigate(stroke.key(), ctrl, shift);
                return InteractionResult.handled();
            }
            if (localModifiers && ctrl && !shift
                && (stroke.key() == KeyStroke.Key.BACKSPACE || stroke.key() == KeyStroke.Key.DELETE)) {
                return editResult(owner.deleteWord(stroke.key() == KeyStroke.Key.BACKSPACE));
            }
            if (!stroke.modifiers().isEmpty()) {
                return ownsEditingKey(stroke) ? InteractionResult.handled() : InteractionResult.ignored();
            }
            return switch (stroke.key()) {
                case SPACE -> editResult(owner.insertValue(" "));
                case BACKSPACE -> editResult(owner.backspaceValue());
                case DELETE -> editResult(owner.deleteForwardValue());
                case ENTER -> SUBMITTED_RESULT;
                default -> ownsEditingKey(stroke) ? InteractionResult.handled() : InteractionResult.ignored();
            };
        }

        @Override
        public Optional<Point> cursorPosition(FocusContext context) {
            Objects.requireNonNull(context, "context");
            if (!context.focused() || !context.enabled()
                || !InteractionVisibility.FULL_BOUNDS.allows(bounds, context.space().parentClip())) {
                return Optional.empty();
            }
            Point cursorPoint = new Point(bounds.x() + cursorColumn, bounds.y());
            return bounds.contains(cursorPoint) && context.space().parentClip().contains(cursorPoint)
                ? Optional.of(cursorPoint)
                : Optional.empty();
        }

        private InteractionResult<Action> handlePointer(
            PointerEvent pointer,
            FocusContext context
        ) {
            owner.clicks.beforeInput(pointer);
            if (captures(pointer)) {
                if (!context.focused()) {
                    owner.cancelMouseSelection();
                    return InteractionResult.ignored();
                }
                if (pointer.kind() == PointerEvent.Kind.RELEASE) {
                    owner.mouseSelecting = false;
                    owner.wordSelection.clear();
                } else {
                    // Capture keeps terminal coordinates usable beyond the parent's clip.
                    long column = (long) pointer.column() - context.space().terminalOrigin().x() - bounds.x();
                    long target = (long) viewportLeft + column;
                    owner.moveToVisualColumn((int) Math.clamp(target, 0L, Integer.MAX_VALUE), true);
                    owner.clicks.cancel();
                    if (owner.wordSelection.active()) {
                        var range = owner.wordSelection.extend(owner.wordSelection.locate(owner.cursor, owner::wordAt));
                        owner.updateCursor(range.caret(), range.anchor());
                    }
                    int cursorVisual = owner.cursorCellColumn();
                    int left = viewportLeft;
                    if (cursorVisual < left) {
                        left = cursorVisual;
                    } else if ((long) cursorVisual >= (long) left + bounds.width()) {
                        left = Math.max(0, cursorVisual - bounds.width() + 1);
                    }
                    owner.mouseViewportLeft = owner.metrics().visualColumnAt(owner.metrics()
                        .offsetForVisualColumn(left, TerminalText.Bias.CEIL));
                    owner.mouseViewportBounds = bounds;
                }
                return InteractionResult.<Action>handled().withPointerCapture(
                    pointer.kind() == PointerEvent.Kind.RELEASE
                        ? PointerCaptureRequest.RELEASE : PointerCaptureRequest.NONE);
            }
            if (pointer.kind() != PointerEvent.Kind.PRESS
                || pointer.button() != PointerEvent.Button.LEFT) {
                return InteractionResult.ignored();
            }
            Optional<Point> local = context.localPoint(pointer).filter(this::hit);
            if (local.isEmpty()) {
                return InteractionResult.ignored();
            }
            int localColumn = local.orElseThrow().x() - bounds.x();
            long targetVisual = (long) viewportLeft + localColumn;
            owner.moveToVisualColumn((int) Math.min(Integer.MAX_VALUE, targetVisual),
                pointer.modifiers().contains(KeyStroke.Modifier.SHIFT));
            if (pointer.modifiers().contains(KeyStroke.Modifier.SHIFT)) {
                owner.clicks.cancel(); owner.wordSelection.clear();
            } else if (owner.clicks.press(owner.cursor, System.nanoTime())) {
                var range = owner.wordSelection.begin(owner.wordAt(owner.cursor));
                owner.updateCursor(range.caret(), range.anchor());
            } else owner.wordSelection.clear();
            owner.mouseSelecting = true;
            owner.mouseViewportBounds = bounds;
            owner.mouseViewportLeft = viewportLeft;
            return FOCUS_SELF_RESULT.withPointerCapture(PointerCaptureRequest.ACQUIRE);
        }

        public boolean captures(PointerEvent pointer) {
            return owner.captures(pointer);
        }

        public void cancelMouseSelection() {
            owner.cancelMouseSelection();
        }

        private static InteractionResult<Action> editResult(EditResult result) {
            return switch (result) {
                case CHANGED -> VALUE_CHANGED_RESULT;
                case UNCHANGED -> InteractionResult.handled();
                case REJECTED -> INPUT_REJECTED_RESULT;
            };
        }
    }
}
