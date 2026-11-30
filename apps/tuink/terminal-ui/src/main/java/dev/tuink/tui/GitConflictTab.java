package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
import dev.tuink.project.git.*;
import java.nio.file.Path;
import java.net.URI;
import java.util.*;
import java.util.function.Consumer;

/** File-level conflicts never synthesize an editable text merge. */
final class GitConflictTab extends GitFileTab {
    final RepositoryMerge.Conflict conflict;
    GitConflictTab(RepositoryMerge.Conflict conflict,Consumer<String> copy){
        super(List.of(conflict.state().label()+UiSymbols.label(" · ")+conflict.path().label(),UiSymbols.label("F8 → Merge & conflicts → explicit file decision")),summary(conflict),"",-1,copy);this.conflict=conflict;repositoryDirectory=Path.of(URI.create(conflict.state().snapshot().location().workTree()));
    }
    private static List<String> summary(RepositoryMerge.Conflict conflict){
        var lines=new ArrayList<String>();lines.add("Working path: "+conflict.path().label()+UiSymbols.label(" · ")+conflict.fileState()+"\n");
        for(var side:conflict.sides()){lines.add(side.role()+"\n");lines.add("Index path: "+side.path().label()+"\n");lines.add("Mode: "+side.mode()+UiSymbols.label(" · blob: ")+(side.present()?side.objectId():"absent")+"\n");if(!side.problem().isEmpty())lines.add(side.problem()+"\n");}
        lines.add("Choose saved/current/incoming/delete explicitly. Only this path is staged; other unmerged paths remain independent.\n");return lines;
    }
    @Override public String qualifier(){return UiSymbols.label("Conflict · ")+conflict.path().label();}
    @Override public Path captionPath(){return repositoryDirectory;}
    @Override String status(){return UiSymbols.label("Conflict snapshot · F8 Merge & conflicts · Ctrl+F Find · Ctrl+C Copy");}

}
