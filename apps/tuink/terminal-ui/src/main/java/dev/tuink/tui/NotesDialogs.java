package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
import dev.tuiframe.cell.Canvas;
import dev.tuiframe.cell.CellText;
import dev.tuiframe.geometry.Point;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.PointerEvent;
import dev.tuiframe.input.TuiInputEvent;
import dev.tuiframe.text.TerminalPlainText;
import dev.tuiframe.widget.*;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Notes drafts and ordinary modal widgets. Validation is lexical; providers authorize actual paths and writes. */
final class NotesDialogs {
    enum Mode { NEW, PROPERTIES, SETTINGS, ATTACHMENTS, DELETE }
    enum Target { TITLE, TAGS, EXISTING_TAG, FAVORITE, DELETED, NOTES_DIRECTORY, ATTACHMENTS_DIRECTORY, AUTOMATIC,
        ATTACHMENTS, FILE, OPEN, ADD, INSERT, REMOVE, APPLY, CANCEL, PATH }
    enum Kind { NONE, APPLY, CANCEL, ATTACHMENTS, OPEN_ATTACHMENT, ADD_ATTACHMENT, INSERT_LINK, REMOVE_ATTACHMENT }
    record Attachment(String name, boolean available, String detail) {
        Attachment { Objects.requireNonNull(name); detail = detail == null ? "" : detail; }
        Attachment(String name, boolean available) { this(name, available, ""); }
    }
    record Draft(String title, List<String> tags, boolean favorite, boolean deleted, List<String> attachments,
                 String notesDirectory, String attachmentsDirectory, boolean automatic) {
        Draft { tags = List.copyOf(tags); attachments = List.copyOf(attachments); }
    }
    record Action(Kind kind, Draft draft, String attachment) {
        static final Action NONE = new Action(Kind.NONE, null, null);
    }
    static final class State {
        final Mode mode;
        final TextField title = new TextField(), tags = new TextField(), notesDirectory = new TextField(),
            attachmentsDirectory = new TextField(), file = new TextField();
        final FocusManager<Target> focus = new FocusManager<>();
        boolean favorite, deleted, automatic, busy, editable = true;
        String error, warning;
        final Instant created, modified;
        private List<String> attachmentNames = List.of();
        private List<Attachment> attachmentRows = List.of();
        private ListView.State attachmentState = ListView.State.initial();
        private DropDown<String> existingTags;
        private ListView.WrappedText pathText;
        private ListView.State pathState = ListView.State.initial();

        private State(Mode mode, Instant created, Instant modified) { this.mode = mode; this.created = created; this.modified = modified; }
        static State newNote(String title, String defaultTag, boolean favorite) {
            State state = new State(Mode.NEW, null, null);
            state.title.set(title == null ? "" : title); state.favorite = favorite;
            state.tags.set(defaultTag == null || defaultTag.isEmpty() ? "" : tagText(List.of(defaultTag)));
            return state;
        }
        static State newNote(String defaultTag, boolean favorite) { return newNote("", defaultTag, favorite); }
        static State properties(String title, String tags, boolean favorite, boolean deleted, List<String> attachments,
                                Instant created, Instant modified) {
            State state = new State(Mode.PROPERTIES, created, modified);
            state.title.set(title == null ? "" : title); state.tags.set(Objects.requireNonNull(tags));
            state.favorite = favorite; state.deleted = deleted; state.attachmentNames = List.copyOf(attachments);
            return state;
        }
        static State settings(String notesDirectory, String attachmentsDirectory, boolean automatic) {
            State state = new State(Mode.SETTINGS, null, null);
            state.notesDirectory.set(notesDirectory); state.attachmentsDirectory.set(attachmentsDirectory); state.automatic = automatic;
            return state;
        }
        static State attachments(List<Attachment> attachments) {
            State state = new State(Mode.ATTACHMENTS, null, null); state.setAttachments(attachments); return state;
        }
        static State delete(String title, String path) {
            State state = new State(Mode.DELETE, null, null);
            state.title.set(Objects.requireNonNull(title)); Objects.requireNonNull(path);
            state.pathText = ListView.wrappedText(List.of(TerminalPlainText.singleLine(path)));
            return state;
        }
        static State delete(String title) { return delete(title, ""); }
        void setAttachments(List<Attachment> attachments) {
            attachmentRows = List.copyOf(attachments);
            attachmentNames = attachmentRows.stream().map(Attachment::name).toList();
            attachmentState = new ListView.State(Math.min(attachmentState.selectedIndex(), attachments.size() - 1), attachmentState.firstVisibleIndex());
        }
        void knownTags(List<String> tags) {
            var options = new ArrayList<DropDown.Option<String>>();
            options.add(new DropDown.Option<>("", UiSymbols.label("Choose existing tag…")));
            tags.stream().filter(tag -> !tag.isBlank()).distinct().sorted()
                .forEach(tag -> options.add(new DropDown.Option<>(tag, tag)));
            existingTags = options.size() == 1 ? null : new DropDown<>(options, "");
        }
        TextField field(Target target) {
            if (target == null) return null;
            return switch (target) {
                case TITLE -> title; case TAGS -> tags; case NOTES_DIRECTORY -> notesDirectory;
                case ATTACHMENTS_DIRECTORY -> attachmentsDirectory; case FILE -> file; default -> null;
            };
        }
        TextField focusedField() { return field(focus.focused().orElse(null)); }
        Draft draft() {
            return new Draft(title.text(), parseTags(tags.text()), favorite, deleted, attachmentNames,
                notesDirectory.text(), attachmentsDirectory.text(), automatic);
        }
        String validationError() {
            try {
                if (mode == Mode.NEW || mode == Mode.PROPERTIES) {
                    if (title.text().codePoints().anyMatch(Character::isISOControl)) return "The title must be on one line";
                    parseTags(tags.text());
                } else if (mode == Mode.SETTINGS) {
                    requireRelativeDirectory(notesDirectory.text()); requireRelativeDirectory(attachmentsDirectory.text());
                }
                return null;
            } catch (IllegalArgumentException invalid) { return invalid.getMessage(); }
        }
        private Attachment selectedAttachment() {
            int index = attachmentState.selectedIndex();
            return index < 0 || index >= attachmentRows.size() ? null : attachmentRows.get(index);
        }
        private void addExistingTag() {
            if (existingTags == null || existingTags.value().isEmpty()) return;
            try {
                LinkedHashSet<String> selected = new LinkedHashSet<>(parseTags(tags.text()));
                selected.add(existingTags.value()); tags.set(tagText(List.copyOf(selected))); error = null;
            } catch (IllegalArgumentException invalid) { error = invalid.getMessage(); }
            existingTags.setValue("");
        }
        private Action activate(Target target) {
            if (target == Target.CANCEL) return new Action(Kind.CANCEL, null, null);
            if (target == Target.APPLY) {
                error = validationError();
                return error == null && editable ? new Action(Kind.APPLY, draft(), null) : Action.NONE;
            }
            if (target == Target.ATTACHMENTS && mode == Mode.PROPERTIES) {
                error = validationError();
                return error == null ? new Action(Kind.ATTACHMENTS, draft(), null) : Action.NONE;
            }
            if (target == Target.ADD) {
                try { if (!file.text().isBlank()) Path.of(file.text()); }
                catch (IllegalArgumentException invalid) { error = "Invalid file path"; return Action.NONE; }
                return new Action(Kind.ADD_ATTACHMENT, null, file.text());
            }
            Attachment selected = selectedAttachment();
            if (selected == null) return Action.NONE;
            return switch (target) {
                case OPEN -> selected.available() ? new Action(Kind.OPEN_ATTACHMENT, null, selected.name()) : Action.NONE;
                case INSERT -> new Action(Kind.INSERT_LINK, null, selected.name());
                case REMOVE -> new Action(Kind.REMOVE_ATTACHMENT, null, selected.name());
                default -> Action.NONE;
            };
        }
    }
    private NotesDialogs() {}

    static String tagText(List<String> tags) {
        return tags.stream().map(tag -> tag.indexOf(',') >= 0 || tag.indexOf('"') >= 0 || !tag.equals(tag.strip())
            ? '"' + tag.replace("\"", "\"\"") + '"' : tag).collect(java.util.stream.Collectors.joining(", "));
    }
    /** CSV preserves valid tag names containing commas or quotes. Slash remains the hierarchy separator. */
    static List<String> parseTags(String text) {
        ArrayList<String> result = new ArrayList<>();
        int index = 0;
        while (index < text.length()) {
            while (index < text.length() && Character.isWhitespace(text.charAt(index))) index++;
            if (index == text.length()) break;
            StringBuilder value = new StringBuilder();
            if (text.charAt(index) == '"') {
                index++; boolean closed = false;
                while (index < text.length()) {
                    char current = text.charAt(index++);
                    if (current != '"') value.append(current);
                    else if (index < text.length() && text.charAt(index) == '"') { value.append('"'); index++; }
                    else { closed = true; break; }
                }
                if (!closed) throw new IllegalArgumentException("Close the quoted tag name");
                while (index < text.length() && Character.isWhitespace(text.charAt(index))) index++;
                if (index < text.length() && text.charAt(index) != ',') throw new IllegalArgumentException("Separate tag names with commas");
            } else {
                while (index < text.length() && text.charAt(index) != ',') value.append(text.charAt(index++));
                String stripped = value.toString().strip(); value.setLength(0); value.append(stripped);
            }
            String tag = value.toString();
            if (!dev.tuink.notes.NoteMetadata.validTagDepth(tag))
                throw new IllegalArgumentException("Tags support at most " + dev.tuink.notes.NoteMetadata.MAX_TAG_LEVELS + " levels");
            if (tag.isEmpty() || tag.codePoints().anyMatch(Character::isISOControl)
                || java.util.Arrays.stream(tag.split("/", -1)).anyMatch(String::isBlank))
                throw new IllegalArgumentException("Use nonempty tag names and slash-separated levels");
            if (!result.contains(tag)) result.add(tag);
            if (index < text.length()) {
                index++;
                if (text.substring(index).isBlank()) throw new IllegalArgumentException("Enter a tag after the comma");
            }
        }
        return List.copyOf(result);
    }
    private static void requireRelativeDirectory(String text) {
        if (text.isBlank() || text.indexOf('\\') >= 0 || text.indexOf(':') >= 0)
            throw new IllegalArgumentException("Use a directory relative to the notes folder");
        Path path = Path.of(text);
        if (path.isAbsolute() || path.normalize().startsWith(".."))
            throw new IllegalArgumentException("Directories must stay inside the notes folder");
    }
    private static String date(Instant value) {
        return value == null ? UiSymbols.cell('—') : DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault()).format(value);
    }
    static Placement place(State state, Rect viewport) {
        if ((state.busy || !state.editable) && state.existingTags != null) state.existingTags.dismissPopup();
        int width = Math.min(72, viewport.width());
        int desiredHeight = switch (state.mode) { case NEW -> 12; case PROPERTIES -> 17; case SETTINGS, DELETE -> 11; case ATTACHMENTS -> 19; };
        int height = Math.min(desiredHeight, viewport.height());
        String title = switch (state.mode) {
            case NEW -> "New note"; case PROPERTIES -> "Note properties"; case SETTINGS -> "Notes folder settings";
            case ATTACHMENTS -> "Attachments (" + state.attachmentRows.size() + ")";
            case DELETE -> "Delete note permanently";
        };
        boolean compact = width < 42 || height < (state.mode == Mode.PROPERTIES ? 15 : state.mode == Mode.ATTACHMENTS ? 12 : 10);
        CompactDialogView.Placement compactView = compact ? CompactDialogView.place(viewport, title) : null;
        Rect bounds = compact ? compactView.bounds() : new Rect(viewport.x() + (viewport.width() - width) / 2,
            viewport.y() + (viewport.height() - height) / 2, width, height);
        PlacedModal frame = compact ? compactView.frame() : new Modal(width, height, title).layout(bounds);
        FocusSpace space = FocusSpace.root(viewport);
        ArrayList<RoutedTarget<Target, Runnable>> targets = new ArrayList<>();
        ArrayList<Label> labels = new ArrayList<>();
        DropDown<String>.Placement existing = null;
        boolean enabled = !state.busy && state.editable;
        int x = bounds.x() + 2, y = bounds.y() + 2;
        if (!compact) {
            if (state.mode == Mode.NEW || state.mode == Mode.PROPERTIES) {
                field(targets, labels, Target.TITLE, state.title, "Title: ", x, y++, width - 4, space, enabled);
                field(targets, labels, Target.TAGS, state.tags, "Tags: ", x, y++, width - 4, space, enabled);
                if (state.existingTags != null) {
                    existing = state.existingTags.layout(new Rect(x, y, Math.min(width - 4, state.existingTags.width()), 1), viewport);
                    targets.add(new RoutedTarget<>(Target.EXISTING_TAG, existing.mapOutput(action -> (Runnable) () -> {
                        if (action == DropDown.Action.VALUE_CHANGED) state.addExistingTag();
                    }), space, true, enabled));
                }
                y++;
                check(targets, Target.FAVORITE, "Favorite", state.favorite, () -> state.favorite = !state.favorite, x, y++, space, enabled);
                if (state.mode == Mode.PROPERTIES) {
                    check(targets, Target.DELETED, "In Trash", state.deleted, () -> state.deleted = !state.deleted, x, y++, space, enabled);
                    labels.add(new Label(y++, "Created: " + date(state.created)));
                    labels.add(new Label(y++, "Modified: " + date(state.modified)));
                    button(targets, Target.ATTACHMENTS, "Attachments (" + state.attachmentNames.size() + UiSymbols.label(")…"), x, y, space, !state.busy);
                }
                labels.add(new Label(bounds.bottomExclusive() - 4, "Tags: commas separate names; quote names containing commas"));
            } else if (state.mode == Mode.SETTINGS) {
                field(targets, labels, Target.NOTES_DIRECTORY, state.notesDirectory, "Notes: ", x, y++, width - 4, space, enabled);
                field(targets, labels, Target.ATTACHMENTS_DIRECTORY, state.attachmentsDirectory, "Attachments: ", x, y++, width - 4, space, enabled);
                check(targets, Target.AUTOMATIC, "Open this folder in Notes automatically", state.automatic, () -> state.automatic = !state.automatic, x, y++, space, enabled);
                labels.add(new Label(y, "Paths are relative to this folder; use . for its root"));
            } else if (state.mode == Mode.DELETE) {
                labels.add(new Label(y++, "Delete this note permanently?"));
                labels.add(new Label(y++, state.title.text()));
                var path = state.pathText.layout(new Rect(x, y, width - 4, Math.max(1, height - 8)), state.pathState);
                state.pathState = path.state();
                targets.add(new RoutedTarget<>(Target.PATH, path.mapOutput(action -> (Runnable) () -> {
                    if (action instanceof ListView.StateChanged changed) state.pathState = changed.state();
                }), space, true, !state.busy));
                labels.add(new Label(bounds.bottomExclusive() - 4, "Attachments are kept. This action cannot be undone."));
            } else {
                var attachments = new ListView(state.attachmentRows.size(), index -> {
                    Attachment row = state.attachmentRows.get(index);
                    return TerminalPlainText.singleLine(row.name() + (row.available() ? "" : " (unavailable)")
                        + (row.detail().isEmpty() ? "" : UiSymbols.label(" · ") + row.detail()));
                }, state.attachmentState).layout(new Rect(x, y, width - 4, Math.max(1, height - 9)));
                state.attachmentState = attachments.state();
                targets.add(new RoutedTarget<>(Target.ATTACHMENTS, attachments.mapOutput(action -> (Runnable) () -> {
                    if (action instanceof ListView.StateChanged changed) state.attachmentState = changed.state();
                    else if (action instanceof ListView.ItemPressed pressed) state.attachmentState = pressed.state();
                }), space, true, !state.busy));
                y = bounds.bottomExclusive() - 6;
                field(targets, labels, Target.FILE, state.file, "Add file: ", x, y++, width - 4, space, enabled);
                Attachment selected = state.selectedAttachment();
                button(targets, Target.OPEN, "Open", x, y, space, !state.busy && selected != null && selected.available());
                button(targets, Target.ADD, UiSymbols.label("Add…"), x + 9, y, space, enabled);
                button(targets, Target.INSERT, "Insert link", x + 18, y, space, enabled && selected != null);
                button(targets, Target.REMOVE, "Remove", x + 35, y, space, enabled && selected != null);
            }
            var primary = new Button(state.mode == Mode.NEW ? "Create" : state.mode == Mode.DELETE ? "Delete" : "Apply");
            var cancel = new Button(state.mode == Mode.ATTACHMENTS ? "Close" : "Cancel");
            var controls = state.mode == Mode.ATTACHMENTS ? List.of(cancel) : List.of(primary, cancel);
            var positions = DialogActions.layout(bounds, controls);
            if (state.mode != Mode.ATTACHMENTS) targets.add(new RoutedTarget<>(Target.APPLY,
                primary.layout(positions.get(0)).mapOutput(ignored -> (Runnable) () -> {}), space, true, enabled));
            targets.add(new RoutedTarget<>(Target.CANCEL, cancel.layout(positions.get(positions.size() - 1))
                .mapOutput(ignored -> (Runnable) () -> {}), space, true, !state.busy));
        } else {
            if (state.existingTags != null) state.existingTags.dismissPopup();
            Button close = compactView.closeButton();
            targets.add(new RoutedTarget<>(Target.CANCEL, close.layout(CompactDialogView.closeBounds(close))
                .mapOutput(ignored -> (Runnable) () -> {}), space, true, !state.busy));
        }
        var order = new ArrayList<>(targets.stream().map(RoutedTarget::id).toList());
        if (state.mode == Mode.DELETE) { order.remove(Target.CANCEL); order.addFirst(Target.CANCEL); }
        var scope = new FocusScope<>(state, FocusResetPolicy.FIRST_FOCUSABLE, targets, order, order);
        state.focus.context(scope, compact || state.mode == Mode.DELETE ? Target.CANCEL : state.mode == Mode.SETTINGS ? Target.NOTES_DIRECTORY
            : state.mode == Mode.ATTACHMENTS ? Target.ATTACHMENTS : Target.TITLE);
        return new Placement(state, frame, scope, List.copyOf(labels), compactView, existing);
    }
    private static void field(List<RoutedTarget<Target, Runnable>> targets, List<Label> labels, Target id, TextField field,
                              String label, int x, int y, int width, FocusSpace space, boolean enabled) {
        labels.add(new Label(y, label)); int offset = CellText.width(label);
        targets.add(new RoutedTarget<>(id, field.layout(new Rect(x + offset, y, Math.max(0, width - offset), 1))
            .mapOutput(ignored -> (Runnable) () -> {}), space, true, enabled));
    }
    private static void check(List<RoutedTarget<Target, Runnable>> targets, Target id, String label, boolean checked,
                              Runnable action, int x, int y, FocusSpace space, boolean enabled) {
        CheckButton button = new CheckButton(label, checked);
        targets.add(new RoutedTarget<>(id, button.layout(new Rect(x, y, button.width(), 1)).mapOutput(ignored -> action), space, true, enabled));
    }
    private static void button(List<RoutedTarget<Target, Runnable>> targets, Target id, String label,
                               int x, int y, FocusSpace space, boolean enabled) {
        Button button = new Button(label);
        targets.add(new RoutedTarget<>(id, button.layout(new Rect(x, y, button.width(), 1))
            .mapOutput(ignored -> (Runnable) () -> {}), space, true, enabled));
    }
    record Label(int y, String text) {}
    record Placement(State state, PlacedModal frame, FocusScope<Target, Runnable> scope, List<Label> labels,
                     CompactDialogView.Placement compact, DropDown<String>.Placement existingTags) {
        Rect bounds() { return frame.bounds(); }
        boolean popupOpen() { return existingTags != null && existingTags.popupOpen(); }
        Optional<Point> cursor() {
            if (popupOpen()) return Optional.empty();
            Target target = state.focus.focused().orElse(null);
            if (target == null) return Optional.empty();
            var placed = scope.target(target).orElse(null);
            var context = state.focus.peekContext(scope, target).orElse(null);
            if (placed == null || context == null || !(placed.placement() instanceof PlacedCursorSource cursor)) return Optional.empty();
            return cursor.cursorPosition(context).flatMap(context.space()::terminalPoint);
        }
        Action handle(TuiInputEvent event, WindowPointerCapture capture, Object surface) {
            if (state.busy) return Action.NONE;
            if (popupOpen()) {
                var result = existingTags.handle(event, new FocusContext(true, state.editable, FocusSpace.root(bounds())));
                if (result.output().orElse(null) == DropDown.Action.VALUE_CHANGED) state.addExistingTag();
                return Action.NONE;
            }
            if (event instanceof KeyStroke key && key.key() == KeyStroke.Key.ESCAPE)
                return new Action(Kind.CANCEL, null, null);
            if (event instanceof PointerEvent pointer && pointer.kind() == PointerEvent.Kind.PRESS
                && pointer.button() == PointerEvent.Button.LEFT && frame.closeHit(pointer.row(), pointer.column()))
                return new Action(Kind.CANCEL, null, null);
            var route = state.focus.route(scope, event);
            if (route.navigationConsumed() || route.target().isEmpty()) return Action.NONE;
            var target = route.target().orElseThrow();
            String before = state.focusedField() == null ? null : state.focusedField().text();
            var result = FieldInputDispatcher.event(state.field(target.id()), event, 16 * 1024,
                input -> target.placement().handle(input, route.context().orElseThrow()),
                (Runnable) () -> state.error = "Text input is too large");
            state.focus.apply(scope, target.id(), result.focusRequest());
            result.output().ifPresent(Runnable::run);
            if (capture != null) capture.observe(surface, scope, target.id(), result);
            if (before != null && state.field(target.id()) != null && !before.equals(state.field(target.id()).text())) state.error = null;
            if (result.output().isPresent() && switch (target.id()) {
                case APPLY, CANCEL, OPEN, ADD, INSERT, REMOVE -> true;
                case ATTACHMENTS -> state.mode == Mode.PROPERTIES;
                default -> false;
            }) return state.activate(target.id());
            return Action.NONE;
        }
        void paint(Canvas canvas, Theme theme) {
            if (compact != null) { compact.paint(canvas, theme, state.busy ? WidgetState.DISABLED : WidgetState.FOCUSED); return; }
            frame.paint(canvas, theme, WidgetState.NORMAL);
            var style = theme.resolveStyle(WidgetThemeKeys.MODAL_BODY);
            for (Label label : labels) CellText.drawClipped(canvas, bounds().x() + 2, label.y(),
                TerminalPlainText.singleLine(label.text()), style, Math.max(0, bounds().width() - 4));
            String message = state.error != null ? state.error : state.warning;
            DialogMessage.paint(canvas, theme, new Rect(bounds().x() + 2, bounds().bottomExclusive() - 3, Math.max(0, bounds().width() - 4), 1), message, state.error != null);
            for (var target : scope.targets()) target.placement().paint(canvas, theme,
                state.focus.peekContext(scope, target.id()).orElseThrow().widgetState());
            if (existingTags != null) existingTags.paintPopup(canvas, theme, WidgetState.FOCUSED);
        }
    }
}
