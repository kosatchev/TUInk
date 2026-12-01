package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
import dev.tuink.editor.document.PresentationId;
import dev.tuink.editor.language.LanguageId;
import dev.tuink.tui.command.TuinkCommand;
import java.util.Objects;

/** Immutable command capabilities; construction reads cached UI/session state only. */
record ActiveSurface(PresentationId presentationId, Kind kind, Focus focus, ModalScope modalScope,
    boolean reading, boolean documentLocked, boolean windowIoBusy, boolean mouseAvailable,
    boolean syntaxDecorationsAvailable, boolean wrapLines, LanguageId language,
    boolean externalBound, boolean externalNotice, boolean frozenCanUndo, boolean frozenCanRedo, boolean logMode,
    PresentationCommands.Capabilities capabilities) {
    enum Kind { SOURCE, LIVE_PREVIEW, FROZEN_PREVIEW, PROJECTION }
    enum Focus { CONTENT, EDITABLE_TEXT, CONTROL }
    enum ModalScope { NONE, PRESENTATION, WINDOW }

    ActiveSurface {
        Objects.requireNonNull(presentationId); Objects.requireNonNull(kind);
        Objects.requireNonNull(focus); Objects.requireNonNull(modalScope); Objects.requireNonNull(language);
        Objects.requireNonNull(capabilities);
        reading = reading || kind != Kind.SOURCE || logMode;
    }

    ActiveSurface(PresentationId presentationId, Kind kind, Focus focus, ModalScope modalScope,
        boolean reading, boolean documentLocked, boolean windowIoBusy, boolean mouseAvailable,
        boolean syntaxDecorationsAvailable, boolean wrapLines, LanguageId language,
        boolean externalBound, boolean externalNotice, boolean frozenCanUndo, boolean frozenCanRedo, boolean logMode) {
        this(presentationId, kind, focus, modalScope, reading, documentLocked, windowIoBusy,
            mouseAvailable, syntaxDecorationsAvailable, wrapLines, language, externalBound, externalNotice,
            frozenCanUndo, frozenCanRedo, logMode, defaultCapabilities(kind));
    }

    ActiveSurface(PresentationId presentationId, Kind kind, Focus focus, ModalScope modalScope,
        boolean reading, boolean documentLocked, boolean windowIoBusy, boolean mouseAvailable,
        boolean syntaxDecorationsAvailable, boolean wrapLines, LanguageId language,
        boolean externalBound, boolean externalNotice, boolean frozenCanUndo, boolean frozenCanRedo) {
        this(presentationId, kind, focus, modalScope, reading, documentLocked, windowIoBusy,
            mouseAvailable, syntaxDecorationsAvailable, wrapLines, language, externalBound, externalNotice,
            frozenCanUndo, frozenCanRedo, false);
    }

    ActiveSurface(PresentationId presentationId, Kind kind, Focus focus, ModalScope modalScope,
        boolean reading, boolean documentLocked, boolean windowIoBusy, boolean mouseAvailable,
        boolean syntaxDecorationsAvailable, boolean wrapLines, LanguageId language) {
        this(presentationId, kind, focus, modalScope, reading, documentLocked, windowIoBusy,
            mouseAvailable, syntaxDecorationsAvailable, wrapLines, language, false, false, false, false, false);
    }

    ActiveSurface withExternal(boolean bound, boolean notice, boolean undo, boolean redo) {
        return new ActiveSurface(presentationId, kind, focus, modalScope, reading, documentLocked,
            windowIoBusy, mouseAvailable, syntaxDecorationsAvailable, wrapLines, language, bound, notice, undo, redo, logMode, capabilities);
    }

    ActiveSurface withRuntime(boolean mouse, boolean syntaxDecorations) {
        return new ActiveSurface(presentationId, kind, focus, modalScope, reading, documentLocked,
            windowIoBusy, mouse, syntaxDecorations, wrapLines, language, externalBound, externalNotice, frozenCanUndo, frozenCanRedo, logMode, capabilities);
    }

    ActiveSurface withKind(Kind next) {
        return new ActiveSurface(presentationId, next, focus, modalScope, reading, documentLocked,
            windowIoBusy, mouseAvailable, syntaxDecorationsAvailable, wrapLines, language, externalBound, externalNotice, frozenCanUndo, frozenCanRedo, logMode,
            defaultCapabilities(next));
    }

    ActiveSurface withFocus(Focus next) {
        return new ActiveSurface(presentationId, kind, next, modalScope, reading, documentLocked,
            windowIoBusy, mouseAvailable, syntaxDecorationsAvailable, wrapLines, language, externalBound, externalNotice, frozenCanUndo, frozenCanRedo, logMode, capabilities);
    }

    ActiveSurface withLogMode(boolean enabled) {
        return new ActiveSurface(presentationId, kind, focus, modalScope, reading, documentLocked,
            windowIoBusy, mouseAvailable, syntaxDecorationsAvailable, wrapLines, language,
            externalBound, externalNotice, frozenCanUndo, frozenCanRedo, enabled, capabilities);
    }

    ActiveSurface withCapabilities(PresentationCommands.Capabilities next) {
        return new ActiveSurface(presentationId, kind, focus, modalScope, reading, documentLocked,
            windowIoBusy, mouseAvailable, syntaxDecorationsAvailable, wrapLines, language,
            externalBound, externalNotice, frozenCanUndo, frozenCanRedo, logMode, next);
    }

    private static PresentationCommands.Capabilities defaultCapabilities(Kind kind) {
        return switch (kind) {
            case SOURCE -> PresentationCommands.Capabilities.SOURCE;
            case LIVE_PREVIEW -> PresentationCommands.Capabilities.LIVE_PREVIEW;
            case FROZEN_PREVIEW -> PresentationCommands.Capabilities.FROZEN_PREVIEW;
            case PROJECTION -> PresentationCommands.Capabilities.NONE;
        };
    }

    boolean preview() { return kind == Kind.LIVE_PREVIEW || kind == Kind.FROZEN_PREVIEW; }
    boolean editableField() { return focus == Focus.EDITABLE_TEXT; }
    boolean documentEditable() { return kind == Kind.SOURCE && !reading && !logMode && !documentLocked && modalScope == ModalScope.NONE; }
    boolean documentWritable() { return documentEditable() && focus == Focus.CONTENT; }

    record Availability(boolean enabled, String reason) {
        private static final Availability AVAILABLE = new Availability(true, "");
    }

    Availability availability(TuinkCommand command) {
        if (command == null) return Availability.AVAILABLE;
        if (!syntaxDecorationsAvailable && switch (command) {
            case VIEW_TOGGLE_SYNTAX, VIEW_TOGGLE_RAINBOW_BRACKETS, SETTINGS_TOGGLE_MARKDOWN_CODE_SYNTAX -> true;
            default -> false;
        }) return new Availability(false, "Syntax styles are unavailable");
        boolean enabled = switch (command) {
            case VIEW_TOGGLE_LOG -> kind == Kind.SOURCE && modalScope == ModalScope.NONE;
            case SETTINGS_GIT_SIGNING,GIT_SUBMODULES,GIT_SUBMODULE_INIT,GIT_SUBMODULE_UPDATE,GIT_SUBMODULE_OPEN,GIT_LFS_STATUS,GIT_LFS_TRACK,GIT_LFS_UNTRACK,GIT_LFS_FETCH,GIT_LFS_PULL,GIT_VERIFY_SIGNATURE,GIT_SEARCH_CHANGED_TEXT,GIT_REBASE_PRESERVE,GIT_BISECT_RUN,GIT_WORKTREES,GIT_WORKTREE_CREATE,GIT_WORKTREE_MOVE,GIT_WORKTREE_LOCK,GIT_WORKTREE_UNLOCK,GIT_WORKTREE_REMOVE,GIT_WORKTREE_REPAIR,GIT_WORKTREE_PRUNE,GIT_EXPORT_PATCH,GIT_IMPORT_PATCH,GIT_EXPORT_COMMITS,GIT_APPLY_SERIES,GIT_IGNORE,GIT_BISECT_STATUS,GIT_BISECT_START,GIT_BISECT_GOOD,GIT_BISECT_BAD,GIT_BISECT_SKIP,GIT_BISECT_RESET,GIT_REFLOG,GIT_RESET,GIT_PUSH_LEASE,GIT_CHERRY_PICK,GIT_REVERT,GIT_REBASE,GIT_INTERACTIVE_REBASE,GIT_PULL_REBASE,GIT_STASH_LIST,GIT_STASH_VIEW,GIT_STASH_CREATE,GIT_STASH_APPLY,GIT_STASH_APPLY_DROP,GIT_STASH_DROP,GIT_STASH_BRANCH,GIT_STATE_DETAILS,GIT_CONFLICTS,GIT_MERGE,GIT_CONTINUE,GIT_SKIP,GIT_ABORT,GIT_CONFLICT_REFRESH,GIT_CONFLICT_BASE,GIT_CONFLICT_CURRENT,GIT_CONFLICT_INCOMING,GIT_RESOLVE_SAVED,GIT_RESOLVE_CURRENT,GIT_RESOLVE_INCOMING,GIT_RESOLVE_DELETE,GIT_MERGE_NEXT,GIT_MERGE_PREVIOUS,GIT_MERGE_USE_CURRENT,GIT_MERGE_USE_INCOMING,GIT_MERGE_USE_BOTH,GIT_MERGE_AUTO,GIT_MERGE_PARALLEL,GIT_MERGE_STACKED,GIT_MERGE_EXIT,GIT_REMOTES,GIT_REMOTE_ADD,GIT_REMOTE_EDIT,GIT_REMOTE_REMOVE,GIT_FETCH,GIT_FETCH_ALL,GIT_PUSH,GIT_PUSH_TAGS,GIT_DELETE_REMOTE_BRANCH,GIT_DELETE_REMOTE_TAG,GIT_PULL_MERGE,GIT_PULL_FF,GIT_CLONE,GIT_INIT,GIT_OPEN, GIT_OPEN_ROOT, GIT_REFRESH, GIT_BRANCHES, GIT_HISTORY, FILE_HISTORY,
                 GIT_SELECTION_OPEN, GIT_SELECTION_MERGE_BASE, GIT_STAGE_SAVED, GIT_STAGE_FILE, GIT_UNSTAGE,
                 GIT_STAGE_ALL, GIT_UNSTAGE_ALL, GIT_COMMIT, GIT_REF_ACTION, GIT_CONTENT_ACTION, SETTINGS_GIT_IDENTITY, SETTINGS_TOGGLE_GIT_AUTO_STAGE,
                 GIT_AMEND,GIT_COMPARE_COMMITS,GIT_HISTORY_FILTERS,GIT_CLEAR_HISTORY_FILTERS,GIT_BLAME_TOGGLE,GIT_BLAME_DETAILS,GIT_BLAME_PREVIOUS,
                 GIT_OPERATION_DETAILS, GIT_OPERATION_STOP, GIT_OPERATION_CHECK -> modalScope == ModalScope.NONE;
            case VIEW_REVEAL_SOURCE -> modalScope == ModalScope.NONE && focus == Focus.CONTENT && capabilities.revealSource();
            case DOCUMENT_SAVE -> !logMode && capabilities.save();
            case DOCUMENT_SAVE_AS -> !logMode && (capabilities.save() || capabilities.export());
            case DOCUMENT_FORMAT, DOCUMENT_REOPEN_ENCODING -> !logMode && kind == Kind.SOURCE;
            case EDIT_UNDO -> documentWritable() && capabilities.history() == PresentationCommands.HistoryOwner.DOCUMENT_TEXT
                || subjectHistoryReady() && frozenCanUndo;
            case EDIT_REDO -> documentWritable() && capabilities.history() == PresentationCommands.HistoryOwner.DOCUMENT_TEXT
                || subjectHistoryReady() && frozenCanRedo;
            case EDIT_TOGGLE_LINE_COMMENT -> documentWritable();
            case EDIT_AUTOFORMAT -> documentWritable() && !windowIoBusy;
            case LANGUAGE_SYMBOLS, LANGUAGE_DEFINITION, LANGUAGE_REFERENCE, LANGUAGE_NEXT_SYMBOL, LANGUAGE_PREVIOUS_SYMBOL ->
                kind == Kind.SOURCE && !logMode && modalScope == ModalScope.NONE && !windowIoBusy && focus == Focus.CONTENT;
            case DOCUMENT_UPDATE_EXTERNAL -> externalBound && externalReady();
            case SEARCH_REPLACE, SEARCH_REPLACE_ALL -> documentEditable();
            case EDIT_COPY, EDIT_SELECT_ALL -> editableField() || focus == Focus.CONTENT && capabilities.copy();
            case SEARCH_OPEN, SEARCH_NEXT, SEARCH_PREVIOUS, SEARCH_CLOSE -> capabilities.search();
            case EDIT_INSERT_NEWLINE -> focus == Focus.CONTROL || editableField() || documentWritable()
                || kind == Kind.PROJECTION && focus == Focus.CONTENT && (capabilities.revealSource() || capabilities.activate());
            case EDIT_INSERT_TAB -> focus == Focus.CONTROL || editableField() || documentWritable()
                || kind == Kind.PROJECTION && focus == Focus.CONTENT && capabilities.search();
            case EDIT_BACKSPACE, EDIT_DELETE_FORWARD ->
                focus == Focus.CONTROL || editableField() || documentWritable();
            case TAB_NEW, TAB_CLOSE, TAB_NEXT, TAB_PREVIOUS, TAB_ACTIVATE -> modalScope != ModalScope.WINDOW;
            case VIEW_TOGGLE_MARKDOWN_PREVIEW -> modalScope != ModalScope.WINDOW
                && !logMode && (preview() || kind == Kind.SOURCE && language == LanguageId.MARKDOWN);
            case VIEW_PREVIEW_COPY_SOURCE, VIEW_PREVIEW_COPY_TABLE_TSV,
                 VIEW_PREVIEW_FOLLOW_LINK, VIEW_PREVIEW_NEXT_HEADING, VIEW_PREVIEW_PREVIOUS_HEADING -> preview();
            case VIEW_TOGGLE_WORD_WRAP -> wrapLines;
            case DOCUMENT_OPEN, DOCUMENT_OPEN_ENCODING, DOCUMENT_RECOVER_DRAFTS, VIEW_CYCLE_THEME -> modalScope != ModalScope.WINDOW;
            // Opening Save As and starting a save have different live/frozen busy
            // policies; the existing subject workflow revalidates those actions.
            default -> !command.editsDocumentText() || editableField() || documentWritable();
        };
        return enabled ? Availability.AVAILABLE : new Availability(false, refusalReason(command));
    }

    boolean allows(TuinkCommand command) { return availability(command).enabled(); }
    String refusal(TuinkCommand command) { return availability(command).reason(); }

    private boolean externalReady() { return modalScope == ModalScope.NONE && !documentLocked && !windowIoBusy; }
    private boolean subjectHistoryReady() {
        return capabilities.history() == PresentationCommands.HistoryOwner.FROZEN_SUBJECT
            && focus == Focus.CONTENT && externalReady();
    }

    private String refusalReason(TuinkCommand command) {
        if (logMode) return UiSymbols.label("Log mode: return to View → Log to enable editing");
        if (command == TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW && !preview() && language != LanguageId.MARKDOWN)
            return "Preview is available for Markdown files";
        if (command == TuinkCommand.VIEW_TOGGLE_WORD_WRAP) return "Enable line wrapping before changing word wrapping";
        if (documentLocked) return "A file operation is already in progress";
        if (kind == Kind.PROJECTION) return "This action is unavailable for this presentation";
        if (command == TuinkCommand.SEARCH_REPLACE || command == TuinkCommand.SEARCH_REPLACE_ALL) {
            if (preview()) return "Markdown preview: return to source to replace text";
            if (reading) return "Reading mode: replace is disabled";
        }
        if (preview()) return "Markdown preview: return to source to edit";
        if (reading) return "Reading mode: editing is disabled";
        return "This action is unavailable for the focused control";
    }
}
