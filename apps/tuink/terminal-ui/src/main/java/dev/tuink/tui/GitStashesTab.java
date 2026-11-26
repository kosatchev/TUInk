package dev.tuink.tui;

import dev.tuink.project.git.*;
import java.net.URI;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.function.Consumer;

/** A captured stash list; actions retain the selected OID and original list version. */
final class GitStashesTab extends GitFileTab {
    final RepositoryStash.Catalog catalog;
    private final Consumer<RepositoryStash.Entry> open;
    GitStashesTab(RepositoryStash.Catalog catalog,Consumer<RepositoryStash.Entry> open,Consumer<String> copy) {
        super(List.of("Stashes · "+catalog.entries().size(),"Enter opens saved Index / Working tree / Untracked · F8 → Stash"),
            catalog.entries().stream().map(e->e.selector()+" · "+GitPath.display(e.message())+" · "+Instant.ofEpochSecond(e.timestamp())+" · "+e.objectId()+"\n").toList(),
            catalog.truncated()?"Stash list limited to 500 entries":catalog.entries().isEmpty()?"No stashes":"",-1,copy);
        this.catalog=catalog;this.open=open;repositoryDirectory=Path.of(URI.create(catalog.snapshot().location().workTree()));
    }
    RepositoryStash.Entry selectedEntry() { int index=selectedIndex()-2;return index>=0&&index<catalog.entries().size()?catalog.entries().get(index):null; }
    @Override public String qualifier() { return "Stashes"; }
    @Override public Path captionPath() { return repositoryDirectory; }
    @Override boolean canActivate() { return !catalog.entries().isEmpty(); }
    @Override void activate(int index) { int at=index-2;if(at>=0&&at<catalog.entries().size())open.accept(catalog.entries().get(at)); }
    @Override String status() { return "Stash list snapshot · F8 Stash · Ctrl+F Find · Ctrl+C Copy"; }
}
