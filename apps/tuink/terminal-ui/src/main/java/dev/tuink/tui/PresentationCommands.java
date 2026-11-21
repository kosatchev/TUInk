package dev.tuink.tui;

import dev.tuink.tui.command.TuinkCommand;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/** Optional, typed operations supplied by a presentation's frontend adapter. */
record PresentationCommands(Copy copy, Search search, Save save, Export export,
    RevealSource revealSource, Activate activate, History history) {
    PresentationCommands(Copy copy, Search search, Save save, Export export, RevealSource revealSource, History history) {
        this(copy, search, save, export, revealSource, null, history);
    }
    static final PresentationCommands NONE = new PresentationCommands(null, null, null, null, null, null);

    enum CopyAction { COPY, SELECT_ALL }
    enum SearchAction { OPEN, NEXT, PREVIOUS, CLOSE }
    enum SaveAction { SAVE, SAVE_AS }
    enum HistoryAction { UNDO, REDO }
    enum HistoryOwner { NONE, DOCUMENT_TEXT, FROZEN_SUBJECT }

    @FunctionalInterface interface Copy { void execute(CopyAction action); }
    @FunctionalInterface interface Search { void execute(SearchAction action); }
    @FunctionalInterface interface Save { void execute(SaveAction action); }
    @FunctionalInterface interface Export { void execute(); }
    @FunctionalInterface interface RevealSource { void execute(); }
    @FunctionalInterface interface Activate { void execute(); }
    record History(HistoryOwner owner, BooleanSupplier canUndo, BooleanSupplier canRedo,
        java.util.function.Consumer<HistoryAction> execute) {
        History {
            Objects.requireNonNull(owner); Objects.requireNonNull(canUndo);
            Objects.requireNonNull(canRedo); Objects.requireNonNull(execute);
            if (owner == HistoryOwner.NONE) throw new IllegalArgumentException("A history port requires its owner");
        }
    }

    /** Cached support only; no callbacks, text reads or filesystem work during menu construction. */
    record Capabilities(boolean copy, boolean search, boolean save, boolean export,
        boolean revealSource, boolean activate, HistoryOwner history) {
        Capabilities(boolean copy, boolean search, boolean save, boolean export, boolean revealSource, HistoryOwner history) {
            this(copy, search, save, export, revealSource, false, history);
        }
        static final Capabilities NONE = new Capabilities(false, false, false, false, false, HistoryOwner.NONE);
        static final Capabilities SOURCE = new Capabilities(true, true, true, false, false, HistoryOwner.DOCUMENT_TEXT);
        static final Capabilities LIVE_PREVIEW = new Capabilities(true, true, true, false, true, HistoryOwner.NONE);
        static final Capabilities FROZEN_PREVIEW = new Capabilities(true, true, true, false, true, HistoryOwner.FROZEN_SUBJECT);
        Capabilities { Objects.requireNonNull(history); }
    }

    Capabilities capabilities() {
        return new Capabilities(copy != null, search != null, save != null, export != null,
            revealSource != null, activate != null, history == null ? HistoryOwner.NONE : history.owner());
    }

    boolean dispatch(TuinkCommand command) {
        if (command == null) return false;
        switch (command) {
            case EDIT_INSERT_NEWLINE -> {
                if (activate == null) return false;
                activate.execute();
            }
            case VIEW_REVEAL_SOURCE -> {
                if (revealSource == null) return false;
                revealSource.execute();
            }
            case EDIT_COPY, EDIT_SELECT_ALL -> {
                if (copy == null) return false;
                copy.execute(command == TuinkCommand.EDIT_COPY ? CopyAction.COPY : CopyAction.SELECT_ALL);
            }
            case SEARCH_OPEN, SEARCH_NEXT, SEARCH_PREVIOUS, SEARCH_CLOSE -> {
                if (search == null) return false;
                search.execute(switch (command) {
                    case SEARCH_OPEN -> SearchAction.OPEN;
                    case SEARCH_NEXT -> SearchAction.NEXT;
                    case SEARCH_PREVIOUS -> SearchAction.PREVIOUS;
                    default -> SearchAction.CLOSE;
                });
            }
            case DOCUMENT_SAVE, DOCUMENT_SAVE_AS -> {
                if (save != null) save.execute(command == TuinkCommand.DOCUMENT_SAVE ? SaveAction.SAVE : SaveAction.SAVE_AS);
                else if (command == TuinkCommand.DOCUMENT_SAVE_AS && export != null) export.execute();
                else return false;
            }
            case EDIT_UNDO, EDIT_REDO -> {
                if (history == null) return false;
                if (command == TuinkCommand.EDIT_UNDO ? history.canUndo().getAsBoolean() : history.canRedo().getAsBoolean())
                    history.execute().accept(command == TuinkCommand.EDIT_UNDO ? HistoryAction.UNDO : HistoryAction.REDO);
            }
            default -> { return false; }
        }
        return true;
    }

    /** Deferred delivery never falls through to a different selected presentation. */
    record Target(UiRecipient recipient, PresentationCommands commands) {
        Target {
            Objects.requireNonNull(recipient); Objects.requireNonNull(commands);
            if (recipient.scope() != UiRecipient.Scope.PRESENTATION)
                throw new IllegalArgumentException("A presentation operation needs a presentation address");
        }
        private boolean current(TerminalEditorApp.SessionContext workspace, TabUiState windowUi) {
            return recipient.current(workspace, windowUi)
                && recipient.presentationId().equals(workspace.activePresentation().presentationId());
        }
        boolean dispatch(TuinkCommand command, TerminalEditorApp.SessionContext workspace, TabUiState windowUi) {
            if (!current(workspace, windowUi)) return true;
            return commands.dispatch(command);
        }
        void revealSource(TerminalEditorApp.SessionContext workspace, TabUiState windowUi) {
            if (current(workspace, windowUi) && commands.revealSource() != null) commands.revealSource().execute();
        }
    }
}
