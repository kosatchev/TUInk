package dev.tuink.core;

import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.storage.StorageOperation;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.IdentityHashMap;
import java.util.Objects;

/**
 * Mutable owner of an immutable line-piece tree. Original ranges retain their
 * source rather than allocating one object per line; edits replace only tree paths.
 * Sources decide how data becomes available, so this buffer owns no I/O or workers.
 */
public final class PersistentLineBuffer implements TextBuffer {
    private static final int CHUNK_LINES = 64;
    private Node root;
    private Frozen frozen;
    private final WorkerReads workerReads;

    public PersistentLineBuffer() {
        root = inserted(List.of(LineText.of("")));
        workerReads = null;
    }

    public PersistentLineBuffer(ImmutableLineSource source) {
        this(source, (WorkerReads) null);
    }

    PersistentLineBuffer(ImmutableLineSource source, WorkerReads workerReads) {
        Objects.requireNonNull(source, "source");
        if (source.lineCount() < 1) throw new IllegalArgumentException("A document needs one logical line");
        if (source.lineCount() > Integer.MAX_VALUE - 8) throw new DocumentEditLimitException();
        root = source instanceof Frozen frozen ? frozen.root : Node.leaf(source, 0, source.lineCount());
        this.workerReads = workerReads;
    }

    private PersistentLineBuffer(Node root) { this(root, null); }

    private PersistentLineBuffer(Node root, WorkerReads workerReads) {
        this.root = root;
        this.workerReads = workerReads;
    }

    /** An independent mutable owner sharing the current immutable version. */
    public PersistentLineBuffer fork() { return new PersistentLineBuffer(root, workerReads); }

    WorkerReads workerReads() { return workerReads; }

    /** Capturing a version neither visits lines nor asks a source to read them. */
    public ImmutableLineSource snapshot() {
        if (root == null) throw new IllegalStateException("A document needs one logical line");
        if (frozen == null) frozen = new Frozen(root);
        return frozen;
    }

    @Override public ImmutableLineSource snapshotSource() { return snapshot(); }

    /** A small immutable descriptor per edited piece, never per original line. */
    static List<Piece> pieces(ImmutableLineSource source) {
        if (!(source instanceof Frozen frozen)) return null;
        List<Piece> pieces = new ArrayList<>();
        collect(frozen.root, 0, pieces);
        return List.copyOf(pieces);
    }

    private static void collect(Node node, int line, List<Piece> pieces) {
        if (node.leaf()) pieces.add(new Piece(node.source, node.from, node.count, line));
        else {
            collect(node.left, line, pieces);
            collect(node.right, line + node.left.count, pieces);
        }
    }

    record Piece(ImmutableLineSource source, int sourceLine, int count, int documentLine) {}

    static PersistentLineBuffer emptyForBuilder() { return new PersistentLineBuffer((Node) null); }

    /** Appends a whole logical range without reading or wrapping its individual lines. */
    void appendSourceRange(ImmutableLineSource source, int from, int to) {
        Objects.checkFromToIndex(from, to, source.lineCount());
        if (from == to) return;
        if (lineCount() + (long) to - from > Integer.MAX_VALUE - 8L) throw new DocumentEditLimitException();
        Node range;
        if (source instanceof Frozen frozenSource) {
            range = split(split(frozenSource.root, to).left, from).right;
        } else range = Node.leaf(source, from, to - from);
        root = concat(root, range);
        frozen = null;
    }

    /** Skips shared original pieces, comparing only ranges whose lineage differs. */
    static boolean sameContent(ImmutableLineSource first, ImmutableLineSource second) {
        return sameContent(first, second, null);
    }

    static boolean sameContent(ImmutableLineSource first, ImmutableLineSource second, StorageOperation operation) {
        if (first.lineCount() != second.lineCount()) return false;
        if (first.lineCount() == 0) return true;
        if (first.contentIdentity() == second.contentIdentity()) return true;
        List<Piece> a = pieces(first), b = pieces(second);
        if (a == null) a = List.of(new Piece(first, 0, first.lineCount(), 0));
        if (b == null) b = List.of(new Piece(second, 0, second.lineCount(), 0));
        int left = 0, right = 0, leftOffset = 0, rightOffset = 0;
        while (left < a.size() && right < b.size()) {
            Piece x = a.get(left), y = b.get(right);
            int count = Math.min(x.count - leftOffset, y.count - rightOffset);
            if (x.source.contentIdentity() == y.source.contentIdentity()
                && x.sourceLine + leftOffset == y.sourceLine + rightOffset) {
                leftOffset += count; rightOffset += count;
            } else {
                if (!comparisonText(x.source, x.sourceLine + leftOffset, operation)
                    .equals(comparisonText(y.source, y.sourceLine + rightOffset, operation))) return false;
                leftOffset++; rightOffset++;
            }
            if (leftOffset == x.count) { left++; leftOffset = 0; }
            if (rightOffset == y.count) { right++; rightOffset = 0; }
        }
        return left == a.size() && right == b.size();
    }

    private static ImmutableText comparisonText(ImmutableLineSource source, int line, StorageOperation operation) {
        if (operation == null) return source.lineText(line);
        try { return source.readLine(line, operation); }
        catch (IOException failure) { throw new UncheckedIOException(failure); }
    }

    @Override public TextBuffer createEmptySibling() {
        return new PersistentLineBuffer(inserted(List.of(LineText.of(""))), workerReads);
    }
    @Override public int lineCount() { return count(root); }
    @Override public String getLine(int line) { return lineText(line).toString(); }
    @Override public LineText lineText(int line) {
        if (workerReads == null) return LineText.of(text(root, line));
        try {
            ImmutableText text = read(root, line, workerReads.operation);
            workerReads.consumed(text);
            return LineText.of(text);
        }
        catch (IOException failure) { throw new UncheckedIOException(failure); }
    }

    /** Mutable worker accounting is shared by its forks, never by captured immutable nodes. */
    static final class WorkerReads {
        final StorageOperation operation;
        private long processedBytes;
        WorkerReads(StorageOperation operation) { this.operation = Objects.requireNonNull(operation, "operation"); }
        void consumed(ImmutableText text) throws IOException {
            long bytes = 2L * text.length();
            processedBytes = processedBytes > Long.MAX_VALUE - bytes ? Long.MAX_VALUE : processedBytes + bytes;
            operation.progress(StorageOperation.Phase.STAGING, processedBytes, -1L);
        }
    }
    @Override public void setLine(int line, String text) { setLineText(line, LineText.of(text)); }
    @Override public void setLineText(int line, LineText text) { replace(line, 1, List.of(text)); }
    @Override public void insertLine(int index, String text) { insertLineText(index, LineText.of(text)); }
    @Override public void insertLineText(int index, LineText text) { replace(index, 0, List.of(text)); }
    @Override public void insertLines(int index, List<String> text) {
        replace(index, 0, text.stream().map(LineText::of).toList());
    }
    @Override public void insertLineTexts(int index, List<LineText> text) { replace(index, 0, text); }
    @Override public String removeLine(int index) {
        String removed = getLine(index);
        replace(index, 1, List.of());
        return removed;
    }
    @Override public void removeLines(int fromIndex, int toIndex) {
        Objects.checkFromToIndex(fromIndex, toIndex, lineCount());
        replace(fromIndex, toIndex - fromIndex, List.of());
    }
    @Override public void clear() { root = inserted(List.of(LineText.of(""))); frozen = null; }

    void replace(int index, int removed, List<LineText> values) {
        Objects.checkFromIndexSize(index, removed, lineCount());
        if (lineCount() - (long) removed + values.size() > Integer.MAX_VALUE - 8L)
            throw new DocumentEditLimitException();
        if (removed == 0 && values.isEmpty()) return;
        Node insertion = inserted(values);
        Split before = split(root, index);
        Split after = split(before.right, removed);
        Node prepared = concat(concat(before.left, insertion), after.right);
        root = prepared;
        frozen = null;
    }

    private static Node inserted(List<LineText> values) {
        Node result = null;
        for (int start = 0; start < values.size(); start += CHUNK_LINES) {
            int length = Math.min(CHUNK_LINES, values.size() - start);
            ImmutableText[] lines = new ImmutableText[length];
            for (int offset = 0; offset < length; offset++) {
                ImmutableText line = Objects.requireNonNull(values.get(start + offset), "line").immutableText();
                if (!line.isWellFormedUtf16() || line.containsLineSeparator())
                    throw new IllegalArgumentException("A buffer requires well-formed logical lines");
                lines[offset] = line;
            }
            result = concat(result, Node.leaf(new EditedLines(lines), 0, length));
        }
        return result;
    }

    private static ImmutableText text(Node root, int line) {
        Objects.checkIndex(line, count(root));
        Node node = root;
        while (!node.leaf()) {
            if (line < node.left.count) node = node.left;
            else { line -= node.left.count; node = node.right; }
        }
        return node.source.lineText(node.from + line);
    }

    private static ImmutableText read(Node root, int line, dev.tuink.editor.document.TextReadOperation operation) throws IOException {
        Objects.checkIndex(line, count(root));
        Node node = root;
        while (!node.leaf()) {
            if (line < node.left.count) node = node.left;
            else { line -= node.left.count; node = node.right; }
        }
        return node.source.readLine(node.from + line, operation);
    }

    private static Split split(Node node, int index) {
        if (node == null || index == 0) return new Split(null, node);
        if (index == node.count) return new Split(node, null);
        if (node.leaf()) return new Split(Node.leaf(node.source, node.from, index),
            Node.leaf(node.source, node.from + index, node.count - index));
        if (index < node.left.count) {
            Split selected = split(node.left, index);
            return new Split(selected.left, concat(selected.right, node.right));
        }
        Split selected = split(node.right, index - node.left.count);
        return new Split(concat(node.left, selected.left), selected.right);
    }

    private static Node concat(Node left, Node right) {
        if (left == null) return right;
        if (right == null) return left;
        if (left.leaf() && right.leaf() && left.source == right.source
            && left.from + (long) left.count == right.from) {
            return Node.leaf(left.source, left.from, Math.addExact(left.count, right.count));
        }
        if (height(left) > height(right) + 1)
            return balance(left.left, concat(left.right, right));
        if (height(right) > height(left) + 1)
            return balance(concat(left, right.left), right.right);
        return Node.branch(left, right);
    }

    private static Node balance(Node left, Node right) {
        if (height(left) > height(right) + 1) {
            if (height(left.left) >= height(left.right))
                return Node.branch(left.left, Node.branch(left.right, right));
            Node middle = left.right;
            return Node.branch(Node.branch(left.left, middle.left), Node.branch(middle.right, right));
        }
        if (height(right) > height(left) + 1) {
            if (height(right.right) >= height(right.left))
                return Node.branch(Node.branch(left, right.left), right.right);
            Node middle = right.left;
            return Node.branch(Node.branch(left, middle.left), Node.branch(middle.right, right.right));
        }
        return Node.branch(left, right);
    }

    private static int count(Node node) { return node == null ? 0 : node.count; }
    private static int height(Node node) { return node == null ? 0 : node.height; }
    private record Split(Node left, Node right) {}

    private static final class Node {
        final Node left, right;
        final ImmutableLineSource source;
        final int from, count, height;
        final long units;
        private Node(Node left, Node right, ImmutableLineSource source, int from, int count, int height) {
            this.left = left; this.right = right; this.source = source;
            this.from = from; this.count = count; this.height = height;
            if (source != null) units = from == 0 && count == source.lineCount() ? source.utf16Length() : -1L;
            else units = left.units < 0 || right.units < 0 ? -1L : Math.addExact(left.units, right.units);
        }
        static Node leaf(ImmutableLineSource source, int from, int count) {
            return new Node(null, null, source, from, count, 1);
        }
        static Node branch(Node left, Node right) {
            if (left == null) return right;
            if (right == null) return left;
            return new Node(left, right, null, 0, Math.addExact(left.count, right.count),
                Math.max(left.height, right.height) + 1);
        }
        boolean leaf() { return source != null; }
    }

    private static final class EditedLines implements ImmutableLineSource {
        private final ImmutableText[] lines;
        private volatile long retained = -2L;
        private EditedLines(ImmutableText[] lines) {
            this.lines = lines;
        }
        @Override public long retainedBytes() {
            long cached = retained;
            if (cached != -2L) return cached;
            long bytes = 64L + 8L * lines.length;
            try {
                for (ImmutableText line : lines) {
                    // Include both block storage and a later materialized String,
                    // plus rope nodes, the text value and its edit/leaf caches.
                    bytes = Math.addExact(bytes, Math.addExact(256L + 4L * line.length(),
                        Math.multiplyExact(96L, line.retainedNodes())));
                }
            } catch (ArithmeticException overflow) { bytes = -1L; }
            retained = bytes;
            return bytes;
        }
        @Override public int lineCount() { return lines.length; }
        @Override public ImmutableText lineText(int line) { return lines[Objects.checkIndex(line, lines.length)]; }
        @Override public long utf16Length() {
            long result = 0;
            for (ImmutableText line : lines) result += line.length();
            return result;
        }
    }

    private static final class Frozen implements ImmutableLineSource {
        private final Node root;
        private Frozen(Node root) { this.root = root; }
        @Override public int lineCount() { return root.count; }
        @Override public long utf16Length() { return root.units; }
        @Override public long retainedBytes() {
            try {
                long bytes = retained(root, new IdentityHashMap<>(), new IdentityHashMap<>(), false);
                return bytes < 0 ? -1L : Math.addExact(64L, bytes);
            } catch (ArithmeticException overflow) { return -1L; }
        }
        @Override public long retainedContentBytes() {
            try {
                long bytes = retained(root, new IdentityHashMap<>(), new IdentityHashMap<>(), true);
                return bytes < 0 ? -1L : Math.addExact(64L, bytes);
            } catch (ArithmeticException overflow) { return -1L; }
        }
        @Override public void releaseRebuildableCaches() {
            releaseCaches(root, new IdentityHashMap<>(), new IdentityHashMap<>());
        }
        @Override public ImmutableText lineText(int line) { return text(root, line); }
        @Override public ImmutableText readLine(int line, dev.tuink.editor.document.TextReadOperation operation) throws IOException {
            return read(root, line, operation);
        }
        @Override public List<ImmutableLineSource.Span> spans() {
            List<Piece> pieces = PersistentLineBuffer.pieces(this);
            List<ImmutableLineSource.Span> result = new ArrayList<>(pieces.size());
            for (Piece piece : pieces) {
                int last = result.size() - 1;
                if (last >= 0) {
                    ImmutableLineSource.Span previous = result.get(last);
                    if (previous.source() == piece.source
                        && previous.firstLine() + (long) previous.lineCount() == piece.sourceLine) {
                        result.set(last, new ImmutableLineSource.Span(previous.source(), previous.firstLine(),
                            Math.addExact(previous.lineCount(), piece.count)));
                        continue;
                    }
                }
                result.add(new ImmutableLineSource.Span(piece.source, piece.sourceLine, piece.count));
            }
            return List.copyOf(result);
        }
        @Override public Object contentIdentity() { return root; }
    }

    private static long retained(Node node, IdentityHashMap<Node, Boolean> nodes,
        IdentityHashMap<Object, Boolean> sources, boolean contentOnly) {
        if (nodes.put(node, Boolean.TRUE) != null) return 0L;
        if (node.leaf()) {
            if (sources.put(node.source.contentIdentity(), Boolean.TRUE) != null) return 96L;
            long bytes = contentOnly ? node.source.retainedContentBytes() : node.source.retainedBytes();
            return bytes < 0 ? -1L : Math.addExact(96L, bytes);
        }
        long left = retained(node.left, nodes, sources, contentOnly);
        if (left < 0) return -1L;
        long right = retained(node.right, nodes, sources, contentOnly);
        return right < 0 ? -1L : Math.addExact(96L, Math.addExact(left, right));
    }

    private static void releaseCaches(Node node, IdentityHashMap<Node, Boolean> nodes,
        IdentityHashMap<Object, Boolean> sources) {
        if (nodes.put(node, Boolean.TRUE) != null) return;
        if (node.leaf()) {
            if (sources.put(node.source.contentIdentity(), Boolean.TRUE) == null)
                node.source.releaseRebuildableCaches();
        } else {
            releaseCaches(node.left, nodes, sources);
            releaseCaches(node.right, nodes, sources);
        }
    }
}
