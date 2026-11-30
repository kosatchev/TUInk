package dev.tuink.tui;

import dev.tuink.project.git.jvm.GitPaths;

import dev.tuiframe.text.UiSymbols;
import dev.tuink.project.git.RepositoryInspect;
import java.nio.file.Path;
import java.net.URI;
import java.util.List;
import java.util.function.Consumer;

final class GitInspectedVersionTab extends GitFileTab {
    final RepositoryInspect.Version version;
    GitInspectedVersionTab(RepositoryInspect.Version version,Consumer<String> copy){
        super(List.of(UiSymbols.label("Previous file revision · read only"),"Commit: "+version.request().target().commitId(),"Path: "+version.request().path().label(),"Blob: "+version.objectId()),version.lines(),version.notice(),-1,copy);
        this.version=version;repositoryDirectory=Path.of(URI.create(version.request().target().location().workTree()));
    }
    @Override public String qualifier(){return "Revision @"+version.request().target().commitId().substring(0,12);}
    @Override public Path captionPath(){return GitPaths.resolveIfSupported(repositoryDirectory,version.request().path()).orElse(null);}
    @Override String status(){return qualifier()+UiSymbols.label(" · ")+version.request().path().label()+UiSymbols.label(" · ")+positionStatus()+UiSymbols.label(" · Ctrl+F Find · Ctrl+C Copy");}
}
