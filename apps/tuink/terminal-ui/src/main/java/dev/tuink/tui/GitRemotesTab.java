package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
import dev.tuink.project.git.RepositoryNetwork;
import java.nio.file.Path;
import java.net.URI;
import java.util.*;
import java.util.function.Consumer;

/** Remotes are a main-area tool list with the usual text selection, Find and scrollbars. */
final class GitRemotesTab extends GitFileTab {
    final RepositoryNetwork.Catalog catalog;
    private Consumer<RepositoryNetwork.Remote> choose=ignored->{};
    GitRemotesTab(RepositoryNetwork.Catalog catalog,Consumer<String> copy){
        super(List.of(UiSymbols.label("Remotes · Enter edit · F8 Remote actions"),""),lines(catalog),"",-1,copy);this.catalog=catalog;
        repositoryDirectory=Path.of(URI.create(catalog.context().location().workTree()));
    }
    private static List<String> lines(RepositoryNetwork.Catalog catalog){
        var lines=new ArrayList<String>();
        for(var remote:catalog.remotes()){
            lines.add(UiSymbols.label("● ")+remote.name()+UiSymbols.label(" · ")+(remote.local()?"Local":UiSymbols.label("Inherited · read only")));
            lines.add("  Fetch: "+String.join(" | ",remote.fetchUrls()));lines.add("  Push:  "+String.join(" | ",remote.pushUrls()));
            lines.add("  Last Fetch: "+(remote.fetchedAt()==null?"unknown":remote.fetchedAt()));lines.add("  "+remote.fetchResult());lines.add("");
        }
        if(lines.isEmpty())lines.add(UiSymbols.label("No remotes · F8 → Remote → Add remote…"));return lines.stream().map(s->s+"\n").toList();
    }
    RepositoryNetwork.Remote selectedRemote(){return catalog.remotes().isEmpty()?null:catalog.remotes().get(Math.clamp((selectedIndex()-2)/6,0,catalog.remotes().size()-1));}
    void onRemote(Consumer<RepositoryNetwork.Remote> callback){choose=callback;}
    @Override boolean canActivate(){return selectedRemote()!=null&&selectedRemote().local();}
    @Override void activate(int row){var remote=selectedRemote();if(remote!=null&&remote.local())choose.accept(remote);}
    @Override public String qualifier(){return "Remotes";}
    @Override public Path captionPath(){return repositoryDirectory;}
    @Override String status(){return UiSymbols.label("Remotes · ")+positionStatus()+UiSymbols.label(" · Enter edit · F8 Remote actions · Ctrl+F Find");}
}
