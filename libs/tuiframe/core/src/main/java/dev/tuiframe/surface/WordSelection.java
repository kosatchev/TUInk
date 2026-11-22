package dev.tuiframe.surface;

import java.util.Comparator;
import java.util.Objects;
import java.util.function.Function;

/** Whole-word drag anchored to the original word; positions remain owned by the presentation. */
public final class WordSelection<P> {
    public record Range<P>(P anchor, P caret) {}
    private final Comparator<P> order;
    private TextSurfaceGeometry.Atom<P> initial;
    private TextSurfaceGeometry.Atom<P> last;
    private P lastTarget;
    public WordSelection(Comparator<P> order) { this.order = Objects.requireNonNull(order); }
    public Range<P> begin(TextSurfaceGeometry.Atom<P> word) {
        initial = Objects.requireNonNull(word);
        last = word; lastTarget = null;
        return new Range<>(word.start(), word.end());
    }
    public Range<P> extend(TextSurfaceGeometry.Atom<P> word) {
        if (initial == null) return begin(word);
        return order.compare(word.start(), initial.start()) < 0
            ? new Range<>(initial.end(), word.start()) : new Range<>(initial.start(), word.end());
    }
    public boolean active() { return initial != null; }
    /** A long word is scanned once while the pointer moves inside its existing immutable range. */
    public TextSurfaceGeometry.Atom<P> locate(P target, Function<P, TextSurfaceGeometry.Atom<P>> lookup) {
        if (last != null && (lastTarget != null && order.compare(target, lastTarget) == 0
            || order.compare(target, last.start()) >= 0 && order.compare(target, last.end()) < 0)) return last;
        last = Objects.requireNonNull(lookup.apply(target)); lastTarget = target;
        return last;
    }
    public void clear() { initial = last = null; lastTarget = null; }
}
