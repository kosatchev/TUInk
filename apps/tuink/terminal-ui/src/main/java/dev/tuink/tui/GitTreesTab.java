package dev.tuink.tui;

import dev.tuink.project.git.RepositoryInspect;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.*;
import dev.tuiframe.widget.WidgetStyleRole;
import java.nio.file.Path;
import java.net.URI;
import java.util.List;
import java.util.function.Consumer;

/** Whole immutable trees use the ordinary expandable file Diff and shared text interactions. */
final class GitTreesTab extends GitTextTab {
    final RepositoryInspect.Trees comparison;
    private final GitDiffFiles files;
    GitTreesTab(RepositoryInspect.Trees comparison,Consumer<String> copy){
        super(-1,copy);this.comparison=comparison;files=GitDiffFiles.trees(comparison);
        files.onChanged(previous->adoptDiffRows(files,previous));resetRows(files.firstFile());
        repositoryDirectory=Path.of(URI.create(comparison.request().context().location().workTree()));
    }
    @Override public String qualifier(){return "Trees · "+comparison.label();}
    @Override public Path captionPath(){var input=files.input(selectedIndex());return input==null?repositoryDirectory:input.path().utf8().map(repositoryDirectory::resolve).orElse(repositoryDirectory);}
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
    @Override String status(){return comparison.label()+" · committed trees · "+positionStatus()+" · Enter expand · Ctrl+F Find · Ctrl+C Copy";}
}
