package dev.tuink.tui;

import dev.tuink.editor.format.DocumentEncoding;
import dev.tuink.editor.format.DocumentFormatSpec;
import dev.tuink.editor.format.DocumentFormatSummary;
import dev.tuink.editor.format.IndentationPolicy;
import dev.tuink.editor.format.LineEndingPolicy;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuiframe.cell.Canvas;
import dev.tuiframe.cell.CellText;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.PointerEvent;
import dev.tuiframe.input.TuiInputEvent;
import dev.tuiframe.text.TerminalPlainText;
import dev.tuiframe.widget.Button;
import dev.tuiframe.widget.FocusManager;
import dev.tuiframe.widget.FocusResetPolicy;
import dev.tuiframe.widget.FocusScope;
import dev.tuiframe.widget.FocusSpace;
import dev.tuiframe.widget.ListView;
import dev.tuiframe.widget.Modal;
import dev.tuiframe.widget.PlacedModal;
import dev.tuiframe.widget.RoutedTarget;
import dev.tuiframe.widget.TextField;
import dev.tuiframe.widget.Theme;
import dev.tuiframe.widget.WidgetState;
import dev.tuiframe.widget.WidgetThemeKeys;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** One retained draft and exact-frame placement for conversion and explicit decoding. */
final class DocumentFormatDialogView {
    enum Purpose { FORMAT, OPEN, REOPEN }
    enum Target { ENCODING, EOL, INDENTATION, SOURCE_STEP, APPLY, CANCEL }
    enum Action { NONE, APPLY, CANCEL }

    static final class State {
        final Purpose purpose;
        final List<DocumentEncoding> encodings;
        final List<String> labels;
        final FocusManager<Target> focus = new FocusManager<>();
        String currentDescription;
        final List<IndentationChoice> indentChoices;
        final TextField sourceStep = new TextField();
        final boolean structuralIndentation;
        final int tabColumns;
        ListView.State encodingList;
        ListView.State eolList = new ListView.State(0, 0);
        ListView.State indentList = new ListView.State(0, 0);
        Target requestedFocus;
        boolean busy;
        boolean confirmDiscard;
        String error;
        private boolean compact;
        private Target focusBeforeCompact;

        State(Purpose purpose, DocumentFormatSummary summary, Target initialFocus, String indentation, int tabWidth,
              int detectedStep, dev.tuink.editor.language.LanguageModule language) {
            this.purpose = purpose;
            this.tabColumns = tabWidth;
            ArrayList<DocumentEncoding> values = new ArrayList<>();
            ArrayList<String> names = new ArrayList<>();
            values.add(null);
            names.add(purpose == Purpose.FORMAT ? "Keep existing" : "Auto");
            for (DocumentEncoding encoding : DocumentEncoding.values()) {
                if (purpose != Purpose.FORMAT && encoding == DocumentEncoding.UTF8_BOM) continue;
                values.add(encoding);
                names.add(purpose != Purpose.FORMAT && encoding == DocumentEncoding.UTF16LE_BOM ? "UTF-16LE"
                    : purpose != Purpose.FORMAT && encoding == DocumentEncoding.UTF16BE_BOM ? "UTF-16BE" : encoding.displayName());
            }
            encodings = Collections.unmodifiableList(values);
            labels = List.copyOf(names);
            DocumentEncoding selected = summary.encoding();
            if (purpose != Purpose.FORMAT && selected == DocumentEncoding.UTF8_BOM) selected = DocumentEncoding.UTF8;
            int index = purpose == Purpose.REOPEN ? Math.max(0, values.indexOf(selected)) : 0;
            encodingList = new ListView.State(index, 0);
            requestedFocus = purpose == Purpose.FORMAT ? initialFocus : Target.ENCODING;
            String encoding = summary.encoding() == null ? summary.charsetName() : summary.encoding().displayName();
            String defaultEnding = switch (summary.defaultLineSeparator()) { case "\r\n" -> "CRLF"; case "\r" -> "CR"; default -> "LF"; };
            String ending = summary.lineEnding().name();
            structuralIndentation = language.indentationCapabilities().levels();
            sourceStep.placeholder(detectedStep > 0 ? detectedStep + " (auto)" : "Unknown");
            var choices = new ArrayList<IndentationChoice>();
            choices.add(new IndentationChoice(IndentationPolicy.KEEP, 0));
            if (language.supportsIndentation(IndentationPolicy.TABS)) choices.add(new IndentationChoice(IndentationPolicy.TABS, 0));
            if (language.supportsIndentation(IndentationPolicy.SPACES)) {
                if (!structuralIndentation) choices.add(new IndentationChoice(IndentationPolicy.SPACES, 0));
                else {
                    for (int step : List.of(2, 4, 8)) choices.add(new IndentationChoice(IndentationPolicy.SPACES, step));
                }
            }
            indentChoices = List.copyOf(choices);
            currentDescription = "Current: " + encoding + " | " + ending
                + (ending.equals(defaultEnding) ? "" : " (new " + defaultEnding + ")")
                + (indentation.isEmpty() ? "" : " | " + indentation + (detectedStep > 0 ? " (" + detectedStep + "/level)" : "")
                    + " | Tab columns " + language.tabColumns(tabWidth)
                    + (language.tabColumns(tabWidth) == tabWidth ? "" : " (display " + tabWidth + ")"));
        }

        void analysis(dev.tuink.editor.language.IndentationSummary summary) {
            sourceStep.placeholder(summary.confidentStep() > 0 ? summary.confidentStep() + " (auto)" : "Unknown");
            if (summary.mixedSteps() || summary.limited()) currentDescription += " | " + summary.explanation();
        }

        DocumentFormatSpec specification() {
            var choice = indentChoices.get(indentList.selectedIndex());
            return new DocumentFormatSpec(encodings.get(encodingList.selectedIndex()),
                LineEndingPolicy.values()[eolList.selectedIndex()], choice.policy(), choice.policy() == IndentationPolicy.KEEP || !structuralIndentation ? 0 : sourceIndentStep(),
                choice.step(),
                structuralIndentation ? dev.tuink.editor.format.IndentationAction.CHANGE_LEVELS
                    : dev.tuink.editor.format.IndentationAction.KEEP_COLUMNS, tabColumns);
        }

        TextField focusedField() { return !busy && focus.focused().orElse(null) == Target.SOURCE_STEP ? sourceStep : null; }

        int sourceIndentStep() { return sourceStep.text().isBlank() ? 0 : Integer.parseInt(sourceStep.text().strip()); }

        String validationError() {
            if (purpose != Purpose.FORMAT || indentChoices.get(indentList.selectedIndex()).policy() == IndentationPolicy.KEEP
                || !structuralIndentation) return null;
            try {
                int step = sourceIndentStep();
                if (!(step == 0 && sourceStep.text().isBlank() || step >= 1 && step <= DocumentFormatSpec.MAX_INDENT_STEP)) throw new NumberFormatException();
            } catch (NumberFormatException ignored) {
                requestedFocus = Target.SOURCE_STEP;
                return "Source step: enter 1..32, or clear the field for Auto";
            }
            return null;
        }

        DocumentOpenMode openMode() {
            DocumentEncoding encoding = encodings.get(encodingList.selectedIndex());
            if (encoding == null) return DocumentOpenMode.DETECT;
            return switch (encoding) {
                case UTF8, UTF8_BOM -> DocumentOpenMode.UTF_8;
                case UTF16LE_BOM -> DocumentOpenMode.UTF_16LE;
                case UTF16BE_BOM -> DocumentOpenMode.UTF_16BE;
                case WINDOWS_1251 -> DocumentOpenMode.WINDOWS_1251;
                case CP866 -> DocumentOpenMode.CP866;
                case KOI8_R -> DocumentOpenMode.KOI8_R;
            };
        }

        void adopt(Target target, ListView.Action action) {
            ListView.State selected = action instanceof ListView.StateChanged changed ? changed.state()
                : action instanceof ListView.ItemPressed pressed ? pressed.state() : null;
            if (selected != null) {
                switch (target) {
                    case ENCODING -> encodingList = selected;
                    case EOL -> eolList = selected;
                    case INDENTATION -> indentList = selected;
                    default -> throw new IllegalArgumentException("Not a format field");
                }
                error = null;
                confirmDiscard = false;
            }
        }
    }

    private record IndentationChoice(IndentationPolicy policy, int step) {
        String label() {
            if (policy == IndentationPolicy.TABS) return "Tabs";
            if (policy != IndentationPolicy.SPACES) return policy.label();
            if (step == 0) return "Spaces";
            return step + " spaces";
        }
    }

    static Placement place(State state, Rect viewport, boolean applyAllowed) {
        boolean compact = viewport.width() < 44 || viewport.height() < 11;
        int width = Math.min(state.purpose == Purpose.FORMAT ? 82 : 66, viewport.width());
        int height = Math.min(state.purpose == Purpose.FORMAT ? 14 : 13, viewport.height());
        Rect bounds = new Rect(viewport.x() + (viewport.width() - width) / 2,
            viewport.y() + (viewport.height() - height) / 2, width, height);
        String title = switch (state.purpose) {
            case FORMAT -> "Document format"; case OPEN -> "Open with encoding"; case REOPEN -> "Reopen with encoding";
        };
        PlacedModal frame = new Modal(width, height, title).layout(bounds);
        FocusSpace space = FocusSpace.root(viewport);
        ArrayList<RoutedTarget<Target, Runnable>> targets = new ArrayList<>();
        ListView.Placement encodings = null;
        ListView.Placement endings = null;
        ListView.Placement indentation = null;
        int contentRows = Math.max(0, height - 6);
        boolean convert = state.purpose == Purpose.FORMAT;
        int inset = convert && width < 46 ? 1 : 2;
        int innerWidth = width - 2 * inset;
        int fieldWidth = (innerWidth - 2) / 3;
        int encodingWidth = convert ? innerWidth - 2 - 2 * fieldWidth : innerWidth;
        TextField.Placement sourceStep = null;
        if (!compact) {
            encodings = new ListView(state.labels.size(), state.labels::get, state.encodingList)
                .layout(new Rect(bounds.x() + inset, bounds.y() + 2, encodingWidth, contentRows));
            state.encodingList = encodings.state();
            targets.add(new RoutedTarget<>(Target.ENCODING,
                encodings.mapOutput(action -> (Runnable) () -> state.adopt(Target.ENCODING, action)),
                space, true, !state.busy));
            if (convert) {
                List<String> labels = List.of("Keep existing", "LF", "CRLF", "CR");
                int secondX = bounds.x() + inset + encodingWidth + 1;
                endings = new ListView(labels.size(), labels::get, state.eolList)
                    .layout(new Rect(secondX, bounds.y() + 2, fieldWidth, contentRows));
                state.eolList = endings.state();
                targets.add(new RoutedTarget<>(Target.EOL,
                    endings.mapOutput(action -> (Runnable) () -> state.adopt(Target.EOL, action)),
                    space, true, !state.busy));
                indentation = new ListView(state.indentChoices.size(), index -> state.indentChoices.get(index).label(), state.indentList)
                    .layout(new Rect(secondX + fieldWidth + 1, bounds.y() + 2, fieldWidth,
                        Math.min(state.indentChoices.size(), Math.max(1, contentRows - (state.indentChoices.size() > 1 ? 3 : 0)))));
                state.indentList = indentation.state();
                targets.add(new RoutedTarget<>(Target.INDENTATION,
                    indentation.mapOutput(action -> (Runnable) () -> state.adopt(Target.INDENTATION, action)),
                    space, true, !state.busy));
                if (state.indentChoices.size() > 1) {
                    sourceStep = state.sourceStep.layout(new Rect(indentation.bounds().x(), indentation.bounds().bottomExclusive() + 2, fieldWidth, 1));
                    targets.add(new RoutedTarget<>(Target.SOURCE_STEP,
                        sourceStep.mapOutput(action -> (Runnable) () -> { state.error = action == TextField.Action.INPUT_REJECTED ? "Input too large" : null; state.confirmDiscard = false; }),
                        space, true, !state.busy));
                }
            }
        }
        String primary = state.purpose == Purpose.FORMAT ? "Apply"
            : state.purpose == Purpose.OPEN ? "Choose file" : state.confirmDiscard ? "Discard and reopen" : "Reopen";
        Button apply = new Button(primary);
        Button cancel = new Button("Cancel");
        int buttonRow = Math.max(bounds.y(), bounds.bottomExclusive() - 2);
        int cancelX = Math.max(bounds.x(), bounds.rightExclusive() - cancel.width() - 2);
        int applyX = Math.max(bounds.x(), cancelX - apply.width() - 2);
        if (!compact) {
            targets.add(new RoutedTarget<>(Target.APPLY, apply.layout(new Rect(applyX, buttonRow, apply.width(), 1))
                .mapOutput(ignored -> (Runnable) () -> {}), space, true, applyAllowed && !state.busy));
        }
        int cancelWidth = Math.min(cancel.width(), bounds.width());
        targets.add(new RoutedTarget<>(Target.CANCEL,
            cancel.layout(new Rect(Math.min(cancelX, Math.max(bounds.x(), bounds.rightExclusive() - cancelWidth)),
                buttonRow, cancelWidth, Math.min(1, bounds.height())))
                .mapOutput(ignored -> (Runnable) () -> {}), space, true, bounds.width() >= cancel.width()));
        List<Target> order = targets.stream().map(RoutedTarget::id).toList();
        FocusScope<Target, Runnable> scope = new FocusScope<>(state, FocusResetPolicy.FIRST_FOCUSABLE,
            targets, order, order);
        if (compact && !state.compact) state.focusBeforeCompact = state.focus.focused().orElse(state.requestedFocus);
        state.focus.context(scope, compact ? Target.CANCEL : Target.ENCODING);
        if (!compact && state.requestedFocus != null) {
            state.focus.focus(scope, state.requestedFocus);
            state.requestedFocus = null;
        } else if (!compact && state.compact && state.focusBeforeCompact != null) {
            state.focus.focus(scope, state.focusBeforeCompact);
        }
        state.compact = compact;
        return new Placement(state, frame, scope, encodings, endings, indentation, sourceStep, compact);
    }

    record Placement(State state, PlacedModal frame, FocusScope<Target, Runnable> scope,
                     ListView.Placement encodings, ListView.Placement endings, ListView.Placement indentation, TextField.Placement sourceStep,
                     boolean compact) {
        Rect bounds() { return frame.bounds(); }

        java.util.Optional<dev.tuiframe.geometry.Point> cursor() {
            if (state.focusedField() == null || sourceStep == null) return java.util.Optional.empty();
            var context = state.focus.peekContext(scope, Target.SOURCE_STEP).orElseThrow();
            return sourceStep.cursorPosition(context).flatMap(context.space()::terminalPoint);
        }

        Action handle(TuiInputEvent event, WindowPointerCapture capture, Object surfaceId) {
            if (event instanceof KeyStroke key && key.modifiers().isEmpty() && key.key() == KeyStroke.Key.ESCAPE) {
                return Action.CANCEL;
            }
            if (event instanceof PointerEvent pointer && pointer.kind() == PointerEvent.Kind.PRESS
                && pointer.button() == PointerEvent.Button.LEFT && frame.closeHit(pointer.row(), pointer.column())) {
                return Action.CANCEL;
            }
            var route = state.focus.route(scope, event);
            if (route.navigationConsumed() || route.target().isEmpty()) return Action.NONE;
            Target target = route.target().orElseThrow().id();
            var result = FieldInputDispatcher.event(state.focusedField(), event, 16,
                input -> route.target().orElseThrow().placement().handle(input, route.context().orElseThrow()),
                (Runnable) () -> state.error = "Input too large");
            state.focus.apply(scope, target, result.focusRequest());
            result.output().ifPresent(Runnable::run);
            capture.observe(surfaceId, scope, target, result);
            if (result.output().isPresent()) {
                if (target == Target.CANCEL) return Action.CANCEL;
                if (target == Target.APPLY) return Action.APPLY;
            }
            if (event instanceof KeyStroke key && key.modifiers().isEmpty() && key.key() == KeyStroke.Key.ENTER
                && (target == Target.ENCODING || target == Target.EOL || target == Target.INDENTATION || target == Target.SOURCE_STEP))
                state.focus.focus(scope, Target.APPLY);
            return Action.NONE;
        }

        void paint(Canvas canvas, Theme theme) {
            frame.paint(canvas, theme, WidgetState.NORMAL);
            var body = theme.resolveStyle(WidgetThemeKeys.MODAL_BODY);
            if (compact) {
                CellText.drawClipped(canvas, bounds().x() + 1, bounds().y() + 1,
                    "Enlarge terminal to 44x11", body, Math.max(0, bounds().width() - 2));
            } else {
                drawHeading(canvas, encodings.bounds(), "Encoding", body);
                if (endings != null) drawHeading(canvas, endings.bounds(), "Line endings", body);
                if (indentation != null) drawHeading(canvas, indentation.bounds(), "Indentation", body);
                if (sourceStep != null) drawHeading(canvas, sourceStep.bounds(), "Source step", body);
                String note = state.busy ? state.purpose == Purpose.FORMAT ? "Checking format; Esc cancels"
                    : "Reading document; Esc cancels" : state.error != null ? state.error
                    : state.confirmDiscard ? "Unsaved edits will be discarded. Cancel keeps them."
                    : state.purpose == Purpose.FORMAT ? state.currentDescription : "Read original file bytes with the selected encoding";
                CellText.drawClipped(canvas, bounds().x() + 2, bounds().bottomExclusive() - 4,
                    TerminalPlainText.singleLine(note), body, Math.max(0, bounds().width() - 4));
            }
            for (Target id : scope.tabOrder()) {
                var target = scope.target(id).orElseThrow();
                var context = state.focus.peekContext(scope, id).orElseThrow();
                target.placement().paint(canvas, theme, context.widgetState());
            }
        }

        private static void drawHeading(Canvas canvas, Rect field, String label, dev.tuiframe.style.CellStyle style) {
            CellText.drawClipped(canvas, field.x(), field.y() - 1, label, style, field.width());
        }
    }
}
