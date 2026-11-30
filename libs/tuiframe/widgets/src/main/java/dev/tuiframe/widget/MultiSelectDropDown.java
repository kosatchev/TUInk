package dev.tuiframe.widget;

import dev.tuiframe.text.UiSymbols;
import dev.tuiframe.cell.Canvas;
import dev.tuiframe.cell.CellText;
import dev.tuiframe.geometry.Point;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.geometry.Size;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.PointerEvent;
import dev.tuiframe.input.TextInput;
import dev.tuiframe.input.TuiInputEvent;
import dev.tuiframe.text.TerminalPlainText;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;

/** A typed checkbox popup. Choosing an item keeps it open; dismissing consumes that input. */
public final class MultiSelectDropDown<T> implements InteractiveWidget<MultiSelectDropDown.Action> {
    public enum Action { OPENED, CLOSED, NAVIGATED, SELECTION_CHANGED }
    public record Option<T>(T value, String label, String description) {
        public Option {
            Objects.requireNonNull(value);
            label = TerminalPlainText.singleLine(Objects.requireNonNull(label));
            description = TerminalPlainText.singleLine(Objects.requireNonNull(description));
            if (label.isBlank()) throw new IllegalArgumentException("option label must not be blank");
        }
        public Option(T value, String label) { this(value, label, ""); }
    }
    private List<Option<T>> options;
    private Set<T> selected = Set.of();
    private final String emptyLabel;
    private String summary;
    private boolean open;
    private int highlighted, firstVisible, controlWidth, optionWidth;

    public MultiSelectDropDown(List<Option<T>> options, Set<T> selected) { this(options, selected, "None"); }
    public MultiSelectDropDown(List<Option<T>> options, Set<T> selected, String emptyLabel) {
        this.emptyLabel = TerminalPlainText.singleLine(Objects.requireNonNull(emptyLabel));
        if (this.emptyLabel.isBlank()) throw new IllegalArgumentException("empty label must not be blank");
        options(options);
        setSelectedValues(selected);
    }
    public List<Option<T>> options() { return options; }
    public Set<T> selectedValues() { return selected; }
    public T highlightedValue() { return options.get(highlighted).value(); }
    public boolean popupOpen() { return open; }
    public String summary() { return summary; }
    public void dismissPopup() { open = false; }

    /** Reconciles by value, preserving the open popup, highlighted item and visible window. */
    public void options(List<Option<T>> values) {
        var next = List.copyOf(values);
        if (next.isEmpty()) throw new IllegalArgumentException("options must not be empty");
        var known = new HashSet<T>(); int preferred = 0;
        for (var option : next) {
            if (!known.add(option.value())) throw new IllegalArgumentException("duplicate option value");
            preferred = Math.max(preferred, 6 + CellText.width(option.label())
                + (option.description().isEmpty() ? 0 : 2 + CellText.width(option.description())));
        }
        if (next.equals(options)) return;
        T highlight = options == null ? null : highlightedValue();
        T first = options == null ? null : options.get(firstVisible).value();
        options = next; optionWidth = preferred;
        int retained = indexOf(highlight);
        highlighted = retained < 0 ? Math.min(highlighted, options.size() - 1) : retained;
        retained = indexOf(first);
        firstVisible = retained < 0 ? Math.min(firstVisible, options.size() - 1) : retained;
        var kept = new HashSet<>(selected); kept.retainAll(known); selected = Set.copyOf(kept);
        updateSummary();
    }
    public void setSelectedValues(Set<T> values) {
        var next = Set.copyOf(values);
        for (T value : next) if (indexOf(value) < 0) throw new IllegalArgumentException("unknown option value");
        if (selected.equals(next)) return;
        selected = next;
        if (!open && !selected.isEmpty() && !selected.contains(highlightedValue())) {
            for (int index = 0; index < options.size(); index++) if (selected.contains(options.get(index).value())) { highlighted = index; break; }
        }
        updateSummary();
    }
    private int indexOf(T value) {
        for (int index = 0; index < options.size(); index++) if (options.get(index).value().equals(value)) return index;
        return -1;
    }
    private void updateSummary() {
        var labels = new ArrayList<String>(2); int count = 0;
        for (var option : options) if (selected.contains(option.value())) {
            if (count++ < 2) labels.add(option.label());
        }
        summary = count == 0 ? emptyLabel : String.join(", ", labels) + (count > 2 ? " +" + (count - 2) : "");
        controlWidth = new Button(summary + " " + UiSymbols.control(true)).width();
    }
    public int width() { return controlWidth; }
    @Override public Size measure(Size available) { return new Size(Math.min(width(), available.width()), Math.min(1, available.height())); }
    @Override public Placement layout(Rect bounds) { return layout(bounds, bounds); }
    public Placement layout(Rect bounds, Rect viewport) { return new Placement(bounds, viewport); }

    public final class Placement implements PlacedPopup<Action> {
        private final Rect bounds, popup;
        private final List<Option<T>> placedOptions;
        private final PlacedInteractiveWidget<Button.Action> control;
        private final int first;
        private Placement(Rect bounds, Rect viewport) {
            this.bounds = Objects.requireNonNull(bounds); Objects.requireNonNull(viewport);
            placedOptions = options;
            String fitted = CellText.fitMiddle(summary, Math.max(0, bounds.width() - 4), 0, 1).text();
            control = new Button(fitted + " " + UiSymbols.control(true)).layout(bounds);
            int preferred = Math.max(width(), optionWidth);
            int width = Math.min(viewport.width(), Math.max(bounds.width(), Math.min(64, preferred)));
            int height = Math.min(options.size(), viewport.height());
            int x = Math.max(viewport.x(), Math.min(bounds.x(), viewport.rightExclusive() - width));
            int y = bounds.bottomExclusive() + (long) height <= viewport.bottomExclusive() ? bounds.bottomExclusive()
                : Math.max(viewport.y(), Math.min(bounds.y() - height, viewport.bottomExclusive() - height));
            popup = new Rect(x, y, width, height);
            int visible = Math.max(1, height);
            firstVisible = Math.max(0, Math.min(firstVisible, options.size() - visible));
            if (highlighted < firstVisible) firstVisible = highlighted;
            else if (highlighted >= firstVisible + visible) firstVisible = Math.max(0, highlighted - visible + 1);
            first = firstVisible;
        }
        @Override public Rect bounds() { return bounds; }
        @Override public boolean interactionReady() { return control.interactionReady(); }
        @Override public Rect popupBounds() { return popup; }
        @Override public boolean popupOpen() { return open; }
        @Override public void dismissPopup() { MultiSelectDropDown.this.dismissPopup(); }
        @Override public void paint(Canvas canvas, Theme theme, WidgetState state) { control.paint(canvas, theme, state); }
        @Override public void paintPopup(Canvas canvas, Theme theme, WidgetState state) {
            if (!open || !state.enabled() || popup.isEmpty()) return;
            var normal = ControlStyles.dropDownPopup(theme); var active = ControlStyles.dropDownPopupSelected(theme);
            int mark = canvas.save();
            try {
                if (!canvas.clip(popup)) return;
                canvas.fill(popup, normal);
                for (int row = 0; row < popup.height(); row++) {
                    int index = first + row; var option = placedOptions.get(index);
                    var style = option.value().equals(highlightedValue()) ? active : normal;
                    canvas.fill(new Rect(popup.x(), popup.y() + row, popup.width(), 1), style);
                    String text = (selected.contains(option.value()) ? "[x] " : "[ ] ") + option.label();
                    if (!option.description().isEmpty() && CellText.width(text) + 5 < popup.width()) text += "  " + option.description();
                    CellText.drawClipped(canvas, popup.x() + 1, popup.y() + row, text, style, Math.max(0, popup.width() - 2));
                }
            } finally { canvas.restore(mark); }
        }
        private InteractionResult<Action> action(Action action) { return InteractionResult.output(action); }
        private InteractionResult<Action> toggle(int index) {
            highlighted = index;
            T value = options.get(index).value();
            var next = new HashSet<>(selected);
            if (!next.remove(value)) next.add(value);
            selected = Set.copyOf(next); updateSummary();
            return action(Action.SELECTION_CHANGED);
        }
        private Optional<Point> point(PointerEvent pointer, FocusContext context) {
            long x = (long) pointer.column() - context.space().terminalOrigin().x();
            long y = (long) pointer.row() - context.space().terminalOrigin().y();
            return x < Integer.MIN_VALUE || x > Integer.MAX_VALUE || y < Integer.MIN_VALUE || y > Integer.MAX_VALUE
                ? Optional.empty() : Optional.of(new Point((int) x, (int) y));
        }
        @Override public InteractionResult<Action> handle(TuiInputEvent event, FocusContext context) {
            Objects.requireNonNull(event); Objects.requireNonNull(context);
            if (!context.enabled()) {
                if (open) { dismissPopup(); return action(Action.CLOSED); }
                return InteractionResult.ignored();
            }
            if (placedOptions != options) return open ? InteractionResult.handled() : InteractionResult.ignored();
            if (event instanceof TextInput text && text.text().equals(" ")) event = KeyStroke.of(KeyStroke.Key.SPACE);
            if (!open) {
                if (!interactionReady() || !InteractionVisibility.FULL_BOUNDS.allows(bounds, context.space().parentClip())) return InteractionResult.ignored();
                boolean arrow = context.focused() && event instanceof KeyStroke key && key.key() == KeyStroke.Key.ARROW_DOWN
                    && (key.modifiers().isEmpty() || key.modifiers().equals(Set.of(KeyStroke.Modifier.ALT)));
                if (arrow || control.handle(event, context).output().isPresent()) {
                    if (popup.isEmpty()) return InteractionResult.handled();
                    open = true; return action(Action.OPENED);
                }
                return InteractionResult.ignored();
            }
            if (event instanceof PointerEvent pointer) {
                var local = point(pointer, context);
                if (pointer.kind() == PointerEvent.Kind.PRESS) {
                    if (local.filter(popup::contains).isPresent() && pointer.button() == PointerEvent.Button.LEFT && pointer.modifiers().isEmpty())
                        return toggle(first + local.orElseThrow().y() - popup.y());
                    dismissPopup(); return action(Action.CLOSED);
                }
                if (pointer.kind() == PointerEvent.Kind.MOVE && local.filter(popup::contains).isPresent()) {
                    highlighted = first + local.orElseThrow().y() - popup.y(); return action(Action.NAVIGATED);
                }
                if (pointer.kind() == PointerEvent.Kind.SCROLL_DOWN || pointer.kind() == PointerEvent.Kind.SCROLL_UP) {
                    highlighted = Math.max(0, Math.min(options.size() - 1,
                        highlighted + (pointer.kind() == PointerEvent.Kind.SCROLL_DOWN ? 1 : -1)));
                    return action(Action.NAVIGATED);
                }
                return InteractionResult.handled();
            }
            if (event instanceof KeyStroke key) {
                if (key.key() == KeyStroke.Key.ESCAPE || key.key() == KeyStroke.Key.TAB
                    || key.key() == KeyStroke.Key.ARROW_LEFT && key.modifiers().isEmpty()) {
                    dismissPopup(); return action(Action.CLOSED);
                }
                if (key.modifiers().isEmpty()) {
                    if (key.key() == KeyStroke.Key.SPACE || key.key() == KeyStroke.Key.ENTER) return toggle(highlighted);
                    int next = switch (key.key()) {
                        case ARROW_DOWN -> Math.min(options.size() - 1, highlighted + 1);
                        case ARROW_UP -> Math.max(0, highlighted - 1);
                        case HOME -> 0; case END -> options.size() - 1;
                        case PAGE_DOWN -> Math.min(options.size() - 1, highlighted + Math.max(1, popup.height()));
                        case PAGE_UP -> Math.max(0, highlighted - Math.max(1, popup.height()));
                        default -> highlighted;
                    };
                    if (next != highlighted) { highlighted = next; return action(Action.NAVIGATED); }
                }
            }
            return InteractionResult.handled();
        }
    }
}
