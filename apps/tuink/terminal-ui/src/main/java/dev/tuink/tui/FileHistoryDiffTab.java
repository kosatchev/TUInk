package dev.tuink.tui;

import dev.tuink.project.git.jvm.GitPaths;

import dev.tuiframe.text.UiSymbols;
import dev.tuink.editor.document.DocumentId;
import dev.tuink.project.git.GitPath;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.PointerEvent;
import dev.tuiframe.input.TuiInputEvent;
import dev.tuiframe.widget.WidgetStyleRole;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

/** Captured session comparison; its lifetime and copy/navigation do not depend on a Git context. */
final class FileHistoryDiffTab extends GitTextTab {
    final DocumentId historyDocument;
    dev.tuink.workbench.history.FileVersion beforeVersion, afterVersion;
    private final Path path;
    private final DiffContent content;
    private final GitDiffFiles files;
    FileHistoryDiffTab(DocumentId owner, Path path, DiffContent content, Consumer<String> copy) {
        super(-1, copy); historyDocument = owner; this.path = path; this.content = content;
        files = GitDiffFiles.captured(content, path == null ? new GitPath("Untitled".getBytes(StandardCharsets.UTF_8)) : GitPaths.relative(path.toAbsolutePath().getParent(),path.toAbsolutePath()));
        files.onChanged(previous -> adoptDiffRows(files, previous)); resetRows(files.firstFile());
    }
    @Override public String qualifier() { return UiSymbols.label("Diff · ") + content.label(); }
    @Override public Path captionPath() { return path; }
    @Override GitDiffFiles diffFiles() { return files; }
    @Override int rowCount() { return files.size(); }
    @Override String rowLabel(int index) { return files.text(index); }
    @Override WidgetStyleRole rowStyle(int index) { return files.row(index).style(); }
    @Override boolean selectableRow(int index) { return files.selectable(index); }
    @Override List<DecorationCell> rowDecorations(int index) { return files.decorations(index); }
    @Override void prepareWidth(int width) { files.width(width); }
    @Override String copyAll() { return files.copyAll(); }
    @Override boolean canActivate() { return true; }
    @Override boolean doubleClickActivates() { return true; }
    @Override boolean singleClickActivates(int index, PointerEvent event, Rect bounds) {
        return files.row(index).kind() == GitDiffFiles.Kind.FILE && event.column() < bounds.x() + 2;
    }
    @Override void activate(int index) { if (files.row(index).kind() == GitDiffFiles.Kind.FILE) files.toggle(index, true); }
    @Override boolean extraInput(TuiInputEvent event) { return diffInput(event); }
    @Override boolean escape() { return clearTextSelection() || files.collapse(selectedIndex()); }
    @Override void nextHunk(boolean reverse) { diffHunk(reverse); }
    @Override String status() { return content.label() + UiSymbols.label(" · captured file versions · ") + positionStatus()
        + UiSymbols.label(" · Shift+arrows select · Ctrl+C copy · Ctrl+F Find"); }
}
