package dev.tuink.tui;

import dev.tuink.workbench.presentation.DocumentPreview;
import dev.tuink.editor.storage.FrozenDocumentSource;
import java.util.Objects;
import dev.tuink.tui.ui.SearchBarView;

/** Owner-thread preview content preparation; surrounding window preparation belongs to WindowChrome. */
final class PreviewPresentationView {
    record Input(WindowChrome.Input window, PreviewTab tab, FrozenDocumentSource source,
        MarkdownPreviewService service, boolean fullRedraw) {
        Input {
            Objects.requireNonNull(window); Objects.requireNonNull(tab); Objects.requireNonNull(source);
            Objects.requireNonNull(service);
        }
    }

    private PreviewPresentationView() {}

    static PreviewFrameComposition prepare(Input input) {
        var window = input.window();
        var preview = input.tab().uiState().preview;
        preview.textOptions(window.preferences().textOptions(dev.tuink.tui.flow.TextViewPreferences.View.MARKDOWN));
        var options = window.tab().searchUi;
        var searchBar = preview.searchVisible ? SearchBarView.buildReadOnly(preview.searchField,
            WindowChrome.documentPane(window).width(), options.caseSensitive(), options.matchMode(), options.wholeWord(), window.tab().searchModes) : null;
        var prepared = WindowChrome.prepare(window, searchBar);
        var surface = window.surface();
        var bounds = prepared.contentBounds(true);
        var editor = input.tab().source() instanceof DocumentPreview.LiveSource live
            ? window.context().source(live.viewId()) : null;
        var log = editor == null ? null : editor.uiState().log;
        var source = log == null ? input.source() : log.previewSource();
        if (source == null) preview.waitForLog(bounds, log.previewProblem());
        else if (!preview.active) preview.activate(source, input.tab().generation(), bounds, input.service());
        else preview.refresh(source, input.tab().generation(), bounds, input.service());
        preview.syncSearchOptions(SearchController.toSearchOptions(window.tab().searchUi));
        var placement = preview.placement(MarkdownPreviewState.Placement.Focus.NONE);
        var chrome = prepared.finish(new WindowChrome.Content(surface, bounds,
            status(input, placement, prepared.documentPane().width(), source, log), null));
        preview.prepareSearch(chrome.search());
        placement = preview.placement(MarkdownPreviewState.Placement.Focus.NONE);
        var layers = chrome.layers();
        boolean overlay = layers.saveAs() != null || layers.confirm() != null || layers.openFile().visible()
            || layers.help() != null || layers.format() != null || layers.explorerDialog() != null;
        var focus = overlay
            ? layers.contentFocused() ? MarkdownPreviewState.Placement.Focus.CONTENT : MarkdownPreviewState.Placement.Focus.NONE
            : surface.focus() == ActiveSurface.Focus.CONTENT ? MarkdownPreviewState.Placement.Focus.CONTENT
                : surface.focus() == ActiveSurface.Focus.EDITABLE_TEXT && placement.searchVisible()
                    ? MarkdownPreviewState.Placement.Focus.QUERY : MarkdownPreviewState.Placement.Focus.NONE;
        placement = placement.withFocus(focus);
        return new PreviewFrameComposition(window.rows(), window.cols(), prepared.contentTopRow(), placement,
            chrome.surface(), layers, chrome.search(), input.fullRedraw());
    }

    private static String status(Input input, MarkdownPreviewState.Placement preview, int columns,
                                 FrozenDocumentSource source, LogModeController log) {
        if (source == null) return log.previewProblem() == null ? "Preparing Markdown preview…" : "Preview unavailable";
        var metadata = source.metadata();
        var mode = log != null && log.previewBehind() ? MarkdownPreviewStatus.Mode.UPDATING
            : input.tab().source() instanceof DocumentPreview.ClosedSnapshot ? MarkdownPreviewStatus.Mode.SNAPSHOT
            : MarkdownPreviewStatus.Mode.LIVE;
        return MarkdownPreviewStatus.text(preview, mode,
            metadata.charset().name(), metadata.bomKind(), input.window().context().activePresentationIndex(),
            input.window().context().presentations().size(), columns);
    }

}
