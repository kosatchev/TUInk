package dev.tuink.tui;

import dev.tuink.editor.command.DocumentCommand;
import dev.tuink.editor.command.DocumentCommandResult;
import dev.tuink.editor.backend.PreparedDocumentEdit;
import dev.tuink.editor.document.TextPosition;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.core.DocumentEditLimitException;
import dev.tuink.editor.search.SearchOptions;
import dev.tuink.core.SearchException;
import dev.tuink.core.SearchWorkBudget;
import dev.tuink.core.TabSession;
import dev.tuink.core.TabSearch;
import dev.tuink.core.TextModel;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuink.tui.ui.ViewportController.CursorPolicy;
import java.util.List;
import java.io.IOException;
import java.util.Objects;
import java.util.function.BooleanSupplier;

/** Search operations on documents; field editing stays in the control router. */
final class SearchCommandHandler {
    private SearchCommandHandler() {}

    record Context(List<TuiDocumentSession> documents, int activeTabIndex, boolean readingMode,
        SearchController.SearchUiOptions options, String query, String replacement) {
        List<TabSession> tabs() { return documents.stream().map(TuiDocumentSession::view).toList(); }
        TuiDocumentSession document(TabSession view) {
            return documents.stream().filter(document -> document.view() == view).findFirst().orElseThrow();
        }
        void select(TabSession view, dev.tuink.core.Position cursor, dev.tuink.core.Position anchor) {
            document(view).execute(new DocumentCommand.Select(DocumentCommand.SelectionAction.RESTORE,
                new TextPosition(cursor.line(), cursor.col()), new TextPosition(anchor.line(), anchor.col())));
        }
    }

    record Result(int activeTabIndex, int matchedCount, boolean documentChanged, CursorPolicy cursorPolicy, String status,
        InputActionDispatcher.StatusLevel statusLevel) {}

    /** A domain refusal is a safe search outcome, independent of provider I/O failure. */
    record PreparedOutcome(PreparedDocumentEdit.Completion completion, String refusal) {
        PreparedOutcome {
            if ((completion == null) == (refusal == null)) throw new IllegalArgumentException("Invalid prepared search outcome");
        }
    }

    static PreparedOutcome performPrepared(PreparedDocumentEdit prepared, StorageOperation operation) throws IOException {
        Objects.requireNonNull(prepared);
        Objects.requireNonNull(operation).checkCancelled();
        try { return new PreparedOutcome(prepared.perform(operation), null); }
        catch (DocumentEditLimitException | SearchException refused) {
            return new PreparedOutcome(null, refused.getMessage());
        }
    }

    static Result execute(TuinkCommand command, Context context, BooleanSupplier revealCurrentSelection) {
        try {
            return SearchWorkBudget.run(SearchPresentation.INTERACTIVE_SEARCH_WORK_LIMIT,
                () -> executeSearch(command, context, revealCurrentSelection));
        } catch (DocumentEditLimitException | SearchException limit) {
            return new Result(context.activeTabIndex(), 0, false, CursorPolicy.PRESERVE,
                limit.getMessage(), InputActionDispatcher.StatusLevel.ERROR);
        }
    }

    static DocumentCommand.Search preparedCommand(TuinkCommand command, Context context) {
        DocumentCommand.SearchAction action = switch (command) {
            case SEARCH_NEXT -> DocumentCommand.SearchAction.NEXT;
            case SEARCH_PREVIOUS -> DocumentCommand.SearchAction.PREVIOUS;
            case SEARCH_REPLACE -> DocumentCommand.SearchAction.REPLACE;
            case SEARCH_REPLACE_ALL -> DocumentCommand.SearchAction.REPLACE_ALL;
            default -> throw new IllegalArgumentException("Not a document search command: " + command);
        };
        return new DocumentCommand.Search(action, context.query(), context.replacement(),
            SearchController.toSearchOptions(context.options()));
    }

    static Result preparedResult(TuinkCommand command, Context context, DocumentCommandResult.Applied applied) {
        boolean found = applied.performed();
        boolean changed = applied.textChanged();
        int matched = applied.affectedCount();
        CursorPolicy policy = changed || applied.viewChanged() ? CursorPolicy.FOLLOW_CURSOR : CursorPolicy.PRESERVE;
        String status;
        var level = InputActionDispatcher.StatusLevel.INFO;
        switch (command) {
            case SEARCH_NEXT, SEARCH_PREVIOUS -> status = found
                ? command == TuinkCommand.SEARCH_NEXT ? "Found next match" : "Found previous match" : "Not found";
            case SEARCH_REPLACE -> status = changed ? "Replaced match"
                : found ? "Match found; text unchanged" : "Nothing to replace";
            case SEARCH_REPLACE_ALL -> {
                status = changed ? "Matched " + matched + " occurrence(s); replacement applied. Undo: Esc, then Ctrl+Z"
                    : matched > 0 ? "Found " + matched + " occurrence(s); text unchanged" : "Nothing to replace";
                if (changed) level = InputActionDispatcher.StatusLevel.WARNING;
            }
            default -> throw new IllegalArgumentException("Not a document search command: " + command);
        }
        return new Result(context.activeTabIndex(), matched, changed, policy, status, level);
    }

    static boolean requiresDetached(Context context) {
        if (context.query() == null || context.query().isEmpty()) return false;
        int start = context.options().allTabs() ? 0 : context.activeTabIndex();
        int end = context.options().allTabs() ? context.documents().size() : start + 1;
        for (int index = start; index < end; index++) {
            TextModel model = context.documents().get(index).view().model();
            if (SearchPresentation.requiresDetachedModel(model)) return true;
        }
        return false;
    }

    static boolean revealSelectedMatch(Context context, BooleanSupplier revealCurrentSelection) {
        return SearchWorkBudget.run(SearchPresentation.INTERACTIVE_SEARCH_WORK_LIMIT, () -> {
            TabSession current = context.documents().get(context.activeTabIndex()).view();
            return SearchSelection.matchesQuery(current.model(), current.state(), context.query(),
                SearchController.toSearchOptions(context.options())) && revealCurrentSelection.getAsBoolean();
        });
    }

    private static Result executeSearch(TuinkCommand command, Context context, BooleanSupplier revealCurrentSelection) {
        var current = context.tabs().get(context.activeTabIndex());
        TuiDocumentSession document = context.document(current);
        SearchOptions options = SearchController.toSearchOptions(context.options());
        boolean allTabs = context.options().allTabs();
        int activeTabIndex = context.activeTabIndex();
        int matchedCount = 0;
        boolean documentChanged = false;
        CursorPolicy policy = CursorPolicy.PRESERVE;
        String status;
        var level = InputActionDispatcher.StatusLevel.INFO;
        switch (command) {
            case SEARCH_NEXT, SEARCH_PREVIOUS -> {
                boolean next = command == TuinkCommand.SEARCH_NEXT;
                boolean found = next && SearchSelection.matchesQuery(current.model(), current.state(), context.query(), options)
                    && revealCurrentSelection.getAsBoolean();
                if (!found && allTabs) {
                    int foundTab = next
                        ? TabSearch.findNextAcrossTabs(context.tabs(), activeTabIndex, context.query(), options, context::select)
                        : TabSearch.findPreviousAcrossTabs(context.tabs(), activeTabIndex, context.query(), options, context::select);
                    found = foundTab >= 0;
                    if (found) activeTabIndex = foundTab;
                } else if (!found) {
                    found = document.execute(new DocumentCommand.Search(next ? DocumentCommand.SearchAction.NEXT
                        : DocumentCommand.SearchAction.PREVIOUS, context.query(), "", options)).performed();
                }
                if (found) policy = CursorPolicy.FOLLOW_CURSOR;
                matchedCount = found ? 1 : 0;
                status = found ? next ? "Found next match" : "Found previous match" : "Not found";
            }
            case SEARCH_REPLACE, SEARCH_REPLACE_ALL -> {
                if (context.readingMode()) {
                    status = "Reading mode: replace is disabled";
                } else if (command == TuinkCommand.SEARCH_REPLACE) {
                    long before = current.model().revision();
                    var cursor = current.state().getCursor();
                    var anchor = current.state().getSelectionAnchor();
                    boolean found = document.execute(new DocumentCommand.Search(DocumentCommand.SearchAction.REPLACE,
                        context.query(), context.replacement(), options)).performed();
                    boolean changed = before != current.model().revision();
                    matchedCount = found ? 1 : 0;
                    documentChanged = changed;
                    if (changed || !cursor.equals(current.state().getCursor())
                        || !java.util.Objects.equals(anchor, current.state().getSelectionAnchor())) policy = CursorPolicy.FOLLOW_CURSOR;
                    status = changed ? "Replaced match" : found ? "Match found; text unchanged" : "Nothing to replace";
                } else {
                    long before = current.model().revision();
                    int matched = document.execute(new DocumentCommand.Search(DocumentCommand.SearchAction.REPLACE_ALL,
                        context.query(), context.replacement(), options)).affectedCount();
                    matchedCount = matched;
                    documentChanged = before != current.model().revision();
                    if (documentChanged) {
                        policy = CursorPolicy.FOLLOW_CURSOR;
                        status = "Matched " + matched + " occurrence(s); replacement applied. Undo: Esc, then Ctrl+Z";
                        level = InputActionDispatcher.StatusLevel.WARNING;
                    } else {
                        status = matched > 0 ? "Found " + matched + " occurrence(s); text unchanged" : "Nothing to replace";
                    }
                }
            }
            default -> throw new IllegalArgumentException("Not a document search command: " + command);
        }
        return new Result(activeTabIndex, matchedCount, documentChanged, policy, status, level);
    }
}
