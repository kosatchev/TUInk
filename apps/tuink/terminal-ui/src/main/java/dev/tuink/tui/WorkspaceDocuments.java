package dev.tuink.tui;

import dev.tuink.core.TabSession;
import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.ViewId;
import dev.tuink.editor.session.document.DocumentSaveSubject;
import dev.tuink.editor.storage.DocumentResource;
import dev.tuink.editor.storage.ResourceBinding;
import dev.tuink.storage.jvm.FileBaseline;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import dev.tuink.storage.jvm.JvmFileAdvisory;
import java.nio.file.Path;
import java.util.List;

/** Resolves open documents without reloading their text or merging recovery drafts. */
final class WorkspaceDocuments {
    private WorkspaceDocuments() {}

    /** A log may follow a file without ever acquiring an editable document or a save baseline. */
    record Entry(TabSession tab, DocumentResource followed) {
        Entry(TabSession tab) {
            this(tab, null);
        }

        ViewId viewId() { return new ViewId(tab.state().viewId()); }

        boolean matches(Path requested) {
            return WorkspaceDocuments.matches(tab.engine().resourceBinding(), followed, requested);
        }
    }

    static List<Entry> entries(List<TerminalEditorApp.EditorTab> tabs) {
        return entries(tabs, null);
    }

    /** The reader just claimed by the finishing request is not a competing open document. */
    static List<Entry> entries(List<TerminalEditorApp.EditorTab> tabs, LogModeController opening) {
        return tabs.stream().map(tab -> {
            var log = tab.uiState().log;
            return log == null || log == opening ? new Entry(tab.tabSession()) : new Entry(tab.tabSession(), log.resource);
        }).toList();
    }

    static boolean matches(ResourceBinding binding, DocumentResource followed, Path requested) {
        return followed == null ? JvmFileAdvisory.matchesOpenResource(binding, requested)
            : JvmFileAdvisory.matchesFollowedResource(followed, requested);
    }

    /** Check the loaded physical target before changing an editor's binding. */
    static DocumentId competingEditor(List<TerminalEditorApp.EditorTab> tabs, DocumentSaveSubject owner,
                                      FileBaseline observed) {
        if (tabs.size() < 2) return null;
        for (var tab : tabs) {
            var other = tab.documentSession().document();
            if (other != owner && JvmFileAdvisory.matchesLoadedTarget(other.binding(), observed))
                return other.documentId();
        }
        return null;
    }

    static int findOpenFile(List<Entry> tabs, int activeIndex, Path requested) {
        if (activeIndex >= 0 && activeIndex < tabs.size() && tabs.get(activeIndex).matches(requested)) {
            return activeIndex;
        }
        return findOtherOpenFile(tabs, activeIndex, requested);
    }

    static int findOtherOpenFile(List<Entry> tabs, int excludedIndex, Path requested) {
        for (int index = 0; index < tabs.size(); index++) {
            if (index != excludedIndex && tabs.get(index).matches(requested)) {
                return index;
            }
        }
        return -1;
    }

    static boolean isPristinePlaceholder(TabSession tab) {
        return JvmDocumentStorage.pathOf(tab.state().getCurrentResource()) == null && !tab.state().isDirty()
            && tab.model().revision() == 0 && tab.model().lineCount() == 1 && tab.model().lineText(0).isEmpty();
    }
}
