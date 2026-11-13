package dev.tuink.editor.storage;

import java.util.AbstractList;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.ListIterator;
import java.util.Iterator;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.io.IOException;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/** Immutable AVL rope of separator runs; edits share every unaffected subtree. */
public final class LineSeparatorSequence extends AbstractList<String> {
    private static final LineSeparatorSequence EMPTY = new LineSeparatorSequence(null);

    private final Node root;

    private LineSeparatorSequence(Node root) {
        this.root = root;
    }

    public static LineSeparatorSequence copyOf(List<String> separators) {
        if (separators instanceof LineSeparatorSequence sequence) {
            return sequence;
        }
        if (separators == null || separators.isEmpty()) {
            return EMPTY;
        }
        List<Node> runs = new ArrayList<>();
        String previous = null;
        int count = 0;
        for (String value : separators) {
            String separator = DocumentFileMetadata.requireLineSeparator(value);
            if (separator.equals(previous)) {
                count++;
            } else {
                if (count > 0) {
                    runs.add(Node.run(previous, count));
                }
                previous = separator;
                count = 1;
            }
        }
        runs.add(Node.run(previous, count));
        return new LineSeparatorSequence(build(runs, 0, runs.size()));
    }

    public static LineSeparatorSequence repeated(String separator, int count) {
        DocumentFileMetadata.requireLineSeparator(separator);
        if (count < 0) {
            throw new IllegalArgumentException("Negative separator count");
        }
        return count == 0 ? EMPTY : new LineSeparatorSequence(Node.run(separator, count));
    }

    /** Retains an already validated stable separator source without reading or expanding its runs. */
    public static LineSeparatorSequence fromSource(ImmutableLineSeparatorSource source) {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(source.contentIdentity(), "source.contentIdentity()");
        int count = source.size();
        if (count < 0) throw new IllegalArgumentException("Negative separator count");
        return count == 0 ? EMPTY : new LineSeparatorSequence(Node.source(source, 0, count));
    }

    /** Explicit detached-worker access, including provider-backed leaves. */
    public static String read(List<String> separators, int index, StorageOperation operation) throws IOException {
        Objects.requireNonNull(operation, "operation");
        if (separators instanceof LineSeparatorSequence sequence) return sequence.read(index, operation);
        operation.checkCancelled();
        String value = DocumentFileMetadata.requireLineSeparator(separators.get(index));
        operation.checkCancelled();
        return value;
    }

    public String read(int index, StorageOperation operation) throws IOException {
        Objects.requireNonNull(operation, "operation");
        operation.checkCancelled();
        Objects.checkIndex(index, size());
        Node node = root;
        while (!node.isLeaf()) {
            if (index < node.left.size) node = node.left;
            else {
                index -= node.left.size;
                node = node.right;
            }
        }
        String value = node.isRun() ? node.separator() : node.source().read(node.sourceOffset() + index, operation);
        operation.checkCancelled();
        return DocumentFileMetadata.requireLineSeparator(value);
    }

    public LineSeparatorSequence replace(int index, int removedCount, LineSeparatorSequence inserted) {
        Objects.checkFromIndexSize(index, removedCount, size());
        if (removedCount == 0 && inserted.isEmpty()) {
            return this;
        }
        if (size() - (long) removedCount + inserted.size() > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Too many line separators");
        }
        Split before = split(root, index);
        Split after = split(before.right(), removedCount);
        Node next = concat(concat(before.left(), inserted.root), after.right());
        return next == null ? EMPTY : new LineSeparatorSequence(next);
    }

    @Override
    public int size() {
        return size(root);
    }

    @Override
    public String get(int index) {
        Objects.checkIndex(index, size());
        Node node = root;
        while (!node.isLeaf()) {
            if (index < node.left.size) {
                node = node.left;
            } else {
                index -= node.left.size;
                node = node.right;
            }
        }
        return node.valueAt(index);
    }

    @Override
    public LineSeparatorSequence subList(int fromIndex, int toIndex) {
        Objects.checkFromToIndex(fromIndex, toIndex, size());
        if (fromIndex == toIndex) {
            return EMPTY;
        }
        if (fromIndex == 0 && toIndex == size()) {
            return this;
        }
        Node selected = split(split(root, toIndex).left(), fromIndex).right();
        return new LineSeparatorSequence(selected);
    }

    @Override public String set(int index, String value) { throw new UnsupportedOperationException(); }
    @Override public void add(int index, String value) { throw new UnsupportedOperationException(); }
    @Override public boolean add(String value) { throw new UnsupportedOperationException(); }
    @Override public boolean addAll(Collection<? extends String> values) { throw new UnsupportedOperationException(); }
    @Override public boolean addAll(int index, Collection<? extends String> values) { throw new UnsupportedOperationException(); }
    @Override public String remove(int index) { throw new UnsupportedOperationException(); }
    @Override public boolean remove(Object value) { throw new UnsupportedOperationException(); }
    @Override public void clear() { throw new UnsupportedOperationException(); }
    @Override public boolean removeAll(Collection<?> values) { throw new UnsupportedOperationException(); }
    @Override public boolean retainAll(Collection<?> values) { throw new UnsupportedOperationException(); }
    @Override public boolean removeIf(Predicate<? super String> predicate) { throw new UnsupportedOperationException(); }
    @Override public void replaceAll(UnaryOperator<String> operator) { throw new UnsupportedOperationException(); }
    @Override public void sort(Comparator<? super String> comparator) { throw new UnsupportedOperationException(); }
    @Override protected void removeRange(int fromIndex, int toIndex) { throw new UnsupportedOperationException(); }

    /** Generic list comparisons retain value semantics, including for explicitly requested provider values. */
    @Override public boolean equals(Object other) {
        if (other == this) return true;
        if (!(other instanceof LineSeparatorSequence sequence) || hasProvider() || sequence.hasProvider()) {
            return super.equals(other);
        }
        return sameRanges(sequence);
    }

    /** Cheap explicit metadata comparison; provider contents are compared by stable range descriptors. */
    public static boolean sameSourceRanges(List<String> first, List<String> second) {
        if (first == second) return true;
        if (!(first instanceof LineSeparatorSequence a) || !(second instanceof LineSeparatorSequence b)) {
            return !providerBacked(first) && !providerBacked(second) && first.equals(second);
        }
        return a.hasProvider() == b.hasProvider() && a.sameRanges(b);
    }

    public static boolean providerBacked(List<String> values) {
        return values instanceof LineSeparatorSequence sequence && sequence.hasProvider();
    }

    /** Returns a known uniform run value, or null without consulting any provider or arbitrary list. */
    public static String uniformValue(List<String> values) {
        if (!(values instanceof LineSeparatorSequence sequence) || sequence.hasProvider()) return null;
        Leaves leaves = new Leaves(sequence.root);
        String separator = null;
        while (leaves.node != null) {
            String value = leaves.node.separator();
            if (separator != null && !separator.equals(value)) return null;
            separator = value;
            leaves.skip(leaves.node.size);
        }
        return separator;
    }

    /** Stable run/source descriptors, traversed lazily without resolving separator values. */
    public Iterable<Span> spans() {
        return () -> new Iterator<>() {
            private final Leaves leaves = new Leaves(root);
            @Override public boolean hasNext() { return leaves.node != null; }
            @Override public Span next() {
                if (!hasNext()) throw new NoSuchElementException();
                Node node = leaves.node;
                Span span = node.isRun() ? new Span(null, 0, node.size, node.separator())
                    : new Span(node.source(), node.sourceOffset(), node.size, null);
                leaves.skip(node.size);
                return span;
            }
        };
    }

    /** A repeated run or a nonempty range of an already validated immutable separator source. */
    public record Span(ImmutableLineSeparatorSource source, int firstIndex, int count, String separator) {
        public Span {
            if (count <= 0) throw new IllegalArgumentException("A separator span must be nonempty");
            if (source == null) {
                if (firstIndex != 0) throw new IllegalArgumentException("A repeated run has no source offset");
                DocumentFileMetadata.requireLineSeparator(separator);
            } else {
                if (separator != null) throw new IllegalArgumentException("A provider span is not a repeated run");
                Objects.checkFromIndexSize(firstIndex, count, source.size());
            }
        }
    }

    private boolean sameRanges(LineSeparatorSequence sequence) {
        if (size() != sequence.size()) return false;
        Leaves first = new Leaves(root), second = new Leaves(sequence.root);
        while (first.node != null) {
            Node a = first.node, b = second.node;
            if (a.isRun() || b.isRun()) {
                if (!a.isRun() || !b.isRun() || !a.separator().equals(b.separator())) return false;
            } else if (a.source().contentIdentity() != b.source().contentIdentity()
                || a.sourceOffset() + (long) first.offset != b.sourceOffset() + (long) second.offset) return false;
            int consumed = Math.min(a.size - first.offset, b.size - second.offset);
            first.skip(consumed);
            second.skip(consumed);
        }
        return second.node == null;
    }

    @Override public int hashCode() {
        if (hasProvider()) return super.hashCode();
        int hash = 1;
        Leaves leaves = new Leaves(root);
        while (leaves.node != null) {
            Node run = leaves.node;
            int power = 1, sum = 0, blockPower = 31, blockSum = 1;
            int count = run.size;
            while (count != 0) {
                if ((count & 1) != 0) {
                    sum = sum * blockPower + blockSum;
                    power *= blockPower;
                }
                blockSum = blockSum * blockPower + blockSum;
                blockPower *= blockPower;
                count >>>= 1;
            }
            hash = hash * power + run.separator().hashCode() * sum;
            leaves.skip(run.size);
        }
        return hash;
    }

    @Override public String toString() {
        return "LineSeparatorSequence[size=" + size() + ", provider=" + hasProvider() + "]";
    }

    private boolean hasProvider() { return root != null && root.hasProvider(); }

    private static final class Leaves {
        private final ArrayDeque<Node> pending = new ArrayDeque<>();
        private Node node;
        private int offset;

        private Leaves(Node root) { descend(root); }
        private void descend(Node next) {
            while (next != null && !next.isLeaf()) {
                pending.push(next.right);
                next = next.left;
            }
            node = next;
            offset = 0;
        }
        private void skip(int count) {
            offset += count;
            if (offset == node.size) descend(pending.isEmpty() ? null : pending.pop());
        }
    }

    @Override
    public ListIterator<String> iterator() {
        return listIterator(0);
    }

    @Override
    public ListIterator<String> listIterator(int index) {
        Objects.checkIndex(index, size() + 1L);
        return new Cursor(index);
    }

    private final class Cursor implements ListIterator<String> {
        private final ArrayDeque<Step> path = new ArrayDeque<>();
        private Node run = root;
        private int offset;
        private int index;

        private Cursor(int index) {
            this.index = index;
            offset = index;
            while (run != null && !run.isLeaf()) {
                boolean left = offset < run.left.size;
                path.push(new Step(run, left));
                if (!left) {
                    offset -= run.left.size;
                }
                run = left ? run.left : run.right;
            }
        }

        @Override
        public boolean hasNext() {
            return index < size();
        }

        @Override
        public String next() {
            if (!hasNext()) {
                throw new NoSuchElementException();
            }
            if (offset == run.size) {
                moveRun(true);
                offset = 0;
            }
            String value = run.valueAt(offset);
            offset++;
            index++;
            return value;
        }

        @Override
        public boolean hasPrevious() {
            return index > 0;
        }

        @Override
        public String previous() {
            if (!hasPrevious()) {
                throw new NoSuchElementException();
            }
            if (offset == 0) {
                moveRun(false);
                offset = run.size;
            }
            String value = run.valueAt(offset - 1);
            offset--;
            index--;
            return value;
        }

        private void moveRun(boolean forward) {
            while (!path.isEmpty()) {
                Step step = path.pop();
                if (step.left() == forward) {
                    path.push(new Step(step.node(), !forward));
                    run = forward ? step.node().right : step.node().left;
                    while (!run.isLeaf()) {
                        path.push(new Step(run, forward));
                        run = forward ? run.left : run.right;
                    }
                    return;
                }
            }
            throw new NoSuchElementException();
        }

        @Override
        public int nextIndex() {
            return index;
        }

        @Override
        public int previousIndex() {
            return index - 1;
        }

        @Override
        public void remove() {
            throw new UnsupportedOperationException();
        }

        @Override
        public void set(String value) {
            throw new UnsupportedOperationException();
        }

        @Override
        public void add(String value) {
            throw new UnsupportedOperationException();
        }
    }

    private static Node build(List<Node> runs, int from, int to) {
        if (to - from == 1) {
            return runs.get(from);
        }
        int middle = from + (to - from) / 2;
        return Node.branch(build(runs, from, middle), build(runs, middle, to));
    }

    private static Split split(Node node, int index) {
        if (index == 0) {
            return new Split(null, node);
        }
        if (index == node.size) {
            return new Split(node, null);
        }
        if (node.isLeaf()) {
            if (!node.isRun()) return new Split(Node.source(node.source(), node.sourceOffset(), index),
                Node.source(node.source(), node.sourceOffset() + index, node.size - index));
            return new Split(Node.run(node.separator(), index), Node.run(node.separator(), node.size - index));
        }
        if (index < node.left.size) {
            Split divided = split(node.left, index);
            return new Split(divided.left(), join(divided.right(), node.right));
        }
        Split divided = split(node.right, index - node.left.size);
        return new Split(join(node.left, divided.left()), divided.right());
    }

    /** Joins runs at the new boundary so repeated edits cannot fragment one run. */
    private static Node concat(Node left, Node right) {
        if (left == null || right == null) {
            return left == null ? right : left;
        }
        Node last = left;
        while (!last.isLeaf()) {
            last = last.right;
        }
        Node first = right;
        while (!first.isLeaf()) {
            first = first.left;
        }
        Node combined;
        if (!last.isRun() && !first.isRun() && last.source() == first.source()
            && last.sourceOffset() + (long) last.size == first.sourceOffset()) {
            combined = Node.source(last.source(), last.sourceOffset(), Math.addExact(last.size, first.size));
        } else if (last.isRun() && first.isRun() && last.separator().equals(first.separator())) {
            combined = Node.run(last.separator(), Math.addExact(last.size, first.size));
        } else {
            return join(left, right);
        }
        return join(join(split(left, left.size - last.size).left(), combined), split(right, first.size).right());
    }

    /** AVL join for trees whose boundary runs are already distinct. */
    private static Node join(Node left, Node right) {
        if (left == null || right == null) {
            return left == null ? right : left;
        }
        if (left.height() > right.height() + 1) {
            return balance(left.left, join(left.right, right));
        }
        if (right.height() > left.height() + 1) {
            return balance(join(left, right.left), right.right);
        }
        return Node.branch(left, right);
    }

    private static Node balance(Node left, Node right) {
        if (left.height() > right.height() + 1) {
            if (left.left.height() >= left.right.height()) {
                return Node.branch(left.left, Node.branch(left.right, right));
            }
            Node middle = left.right;
            return Node.branch(Node.branch(left.left, middle.left), Node.branch(middle.right, right));
        }
        if (right.height() > left.height() + 1) {
            if (right.right.height() >= right.left.height()) {
                return Node.branch(Node.branch(left, right.left), right.right);
            }
            Node middle = right.left;
            return Node.branch(Node.branch(left, middle.left), Node.branch(middle.right, right.right));
        }
        return Node.branch(left, right);
    }

    private static int size(Node node) {
        return node == null ? 0 : node.size;
    }

    private record Split(Node left, Node right) {}

    private record Step(Node node, boolean left) {}

    private static final class Node {
        private final Node left;
        private final Node right;
        // A String run or a source range. Ordinary run nodes keep their original object size.
        private final Object value;
        private final int size;
        // AVL heights need fewer than 32 bits; the sign bit records provider descendants.
        private final int heightFlags;

        private Node(Node left, Node right, Object value, int size, int height) {
            this.left = left;
            this.right = right;
            this.value = value;
            this.size = size;
            boolean provider = value instanceof SourceRange || (left != null && (left.hasProvider() || right.hasProvider()));
            this.heightFlags = height | (provider ? Integer.MIN_VALUE : 0);
        }

        private static Node run(String separator, int count) {
            return new Node(null, null, separator, count, 1);
        }

        private static Node source(ImmutableLineSeparatorSource source, int offset, int count) {
            return new Node(null, null, new SourceRange(source, offset), count, 1);
        }

        private static Node branch(Node left, Node right) {
            return new Node(left, right, null, Math.addExact(left.size, right.size),
                Math.max(left.height(), right.height()) + 1);
        }

        private boolean isRun() { return value instanceof String; }
        private boolean isLeaf() { return left == null; }
        private int height() { return heightFlags & Integer.MAX_VALUE; }
        private boolean hasProvider() { return heightFlags < 0; }
        private String separator() { return (String) value; }
        private ImmutableLineSeparatorSource source() { return ((SourceRange) value).source; }
        private int sourceOffset() { return ((SourceRange) value).offset; }

        private String valueAt(int offset) {
            return isRun() ? separator() : DocumentFileMetadata.requireLineSeparator(source().get(sourceOffset() + offset));
        }
    }

    private record SourceRange(ImmutableLineSeparatorSource source, int offset) {}
}
