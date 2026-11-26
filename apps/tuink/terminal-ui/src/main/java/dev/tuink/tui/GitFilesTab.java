package dev.tuink.tui;

import dev.tuink.project.git.jvm.GitPaths;

import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.*;
import dev.tuiframe.widget.WidgetStyleRole;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

/** Shared file accordion and text interactions for immutable repository trees. */
abstract class GitFilesTab extends GitTextTab {
    protected final GitDiffFiles files;
    GitFilesTab(GitDiffFiles files,Path directory,Consumer<String> copy) {
        super(-1,copy);this.files=files;repositoryDirectory=directory;
        files.onChanged(previous->adoptDiffRows(files,previous));resetRows(files.firstFile());
    }
    @Override public Path captionPath(){var input=files.input(selectedIndex());return input==null?repositoryDirectory:GitPaths.resolveIfSupported(repositoryDirectory,input.path()).orElse(repositoryDirectory);}
    @Override GitDiffFiles diffFiles(){return files;}
    @Override int rowCount(){return files.size();}
    @Override String rowLabel(int i){return files.text(i);}
    @Override WidgetStyleRole rowStyle(int i){return files.row(i).style();}
    @Override boolean selectableRow(int i){return files.selectable(i);}
    @Override List<DecorationCell> rowDecorations(int i){return files.decorations(i);}
    @Override void prepareWidth(int w){files.width(w);}
    @Override String copyAll(){return files.copyAll();}
    @Override boolean canActivate(){return true;}
    @Override boolean doubleClickActivates(){return true;}
    @Override boolean singleClickActivates(int i,PointerEvent event,Rect bounds){return files.row(i).kind()==GitDiffFiles.Kind.FILE&&event.column()<bounds.x()+2;}
    @Override void activate(int i){if(files.row(i).kind()==GitDiffFiles.Kind.FILE)files.toggle(i,contextCurrent);}
    @Override boolean extraInput(TuiInputEvent event){return diffInput(event);}
    @Override boolean escape(){return clearTextSelection()||files.collapse(selectedIndex());}
    @Override void nextHunk(boolean reverse){diffHunk(reverse);}
}
