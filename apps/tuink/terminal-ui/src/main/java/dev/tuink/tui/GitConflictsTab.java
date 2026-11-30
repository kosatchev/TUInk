package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
import dev.tuink.project.git.*;
import java.nio.file.Path;
import java.net.URI;
import java.util.*;
import java.util.function.Consumer;

/** Conflict paths are a main-area list; Enter admits the ordinary Source result. */
final class GitConflictsTab extends GitFileTab {
    final RepositoryMerge.State operation;
    private final Consumer<GitPath> open;
    GitConflictsTab(RepositoryMerge.State operation,Consumer<GitPath> open,Consumer<String> copy){
        super(List.of(operation.label()+UiSymbols.label(" · ")+operation.conflicts().size()+" unresolved paths",UiSymbols.label("Enter opens a conflict · F8 → Current operation")),operation.conflicts().stream().map(p->p.label()+"\n").toList(),operation.conflicts().isEmpty()?"No unmerged paths":"",-1,copy);
        this.operation=operation;this.open=open;repositoryDirectory=Path.of(URI.create(operation.snapshot().location().workTree()));
    }
    @Override public String qualifier(){return "Conflicts";}
    @Override public Path captionPath(){return repositoryDirectory;}
    @Override boolean canActivate(){return !operation.conflicts().isEmpty();}
    @Override void activate(int index){int at=index-2;if(at>=0&&at<operation.conflicts().size())open.accept(operation.conflicts().get(at));}
    @Override String status(){return UiSymbols.label("Conflict snapshot · F8 Merge & conflicts · Ctrl+F Find · Ctrl+C Copy");}

}
