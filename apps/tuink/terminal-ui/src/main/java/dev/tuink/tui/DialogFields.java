package dev.tuink.tui;

import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.TuiInputEvent;
import dev.tuiframe.widget.FocusManager;
import dev.tuiframe.widget.FocusRoute;
import dev.tuiframe.widget.FocusScope;
import dev.tuiframe.widget.InteractionResult;
import dev.tuiframe.widget.PlacedInteractiveWidget;
import dev.tuiframe.widget.TextField;
import dev.tuink.core.EditorClipboard;
import dev.tuink.tui.command.TuinkCommand;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Optional;
import java.util.function.Consumer;

/** A dialog keeps rejected edits across focus changes, redraws and transient messages. */
final class DialogFields<K extends Enum<K>> {
    private final EnumMap<K, TextField> fields;
    private final EnumSet<K> rejected;
    private final FocusManager<K> focus;
    private final int maxUtf16;
    private final Consumer<String> error;

    DialogFields(Class<K> type, FocusManager<K> focus, int maxUtf16, Consumer<String> error) {
        fields = new EnumMap<>(type);
        rejected = EnumSet.noneOf(type);
        this.focus = focus;
        this.maxUtf16 = maxUtf16;
        this.error = error;
    }

    TextField add(K id) {
        var field = new TextField();
        if (fields.putIfAbsent(id, field) != null) throw new IllegalArgumentException("Duplicate field " + id);
        return field;
    }

    TextField focused() { return fields.get(focus.focused().orElse(null)); }
    Optional<TextField> field(K id) { return Optional.ofNullable(fields.get(id)); }

    PlacedInteractiveWidget<Runnable> layout(K id, Rect bounds) {
        return bind(id, fields.get(id).layout(bounds));
    }

    PlacedInteractiveWidget<Runnable> bind(K id, TextField.Placement placement) {
        return placement.mapOutput(action -> () -> edit(id, action));
    }

    InteractionResult<Runnable> handle(FocusRoute<K, Runnable> route, TuiInputEvent event) {
        var target = route.target().orElseThrow();
        return FieldInputDispatcher.event(fields.get(target.id()), event, maxUtf16,
            input -> target.placement().handle(input, route.context().orElseThrow()),
            () -> edit(target.id(), TextField.Action.INPUT_REJECTED));
    }

    FieldInputDispatcher.CommandResult command(TuinkCommand command, EditorClipboard clipboard) {
        K id = focus.focused().orElse(null);
        var result = FieldInputDispatcher.command(command, fields.get(id), clipboard, maxUtf16);
        if (result instanceof FieldInputDispatcher.Applied applied)
            applied.reportTo(action -> edit(id, action));
        return result;
    }

    void edit(K id, TextField.Action action) {
        switch (action) {
            case INPUT_REJECTED -> rejected.add(id);
            case VALUE_CHANGED -> rejected.remove(id);
            case SUBMITTED -> { return; }
        }
        error.accept(rejection());
    }

    String rejection() { return rejected.isEmpty() ? null : "Input too large. Edit the field or cancel"; }

    boolean focusRejected(FocusScope<K, Runnable> scope) {
        if (rejected.isEmpty()) return false;
        focus.focus(scope, rejected.iterator().next());
        error.accept(rejection());
        return true;
    }
}
