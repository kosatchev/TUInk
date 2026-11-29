package dev.tuink.tui;

import dev.tuink.project.git.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

final class GitSubmodulesTab extends GitFileTab {
    final RepositorySubmodules.Catalog catalog;private final Consumer<RepositorySubmodules.Entry> open;
    GitSubmodulesTab(RepositorySubmodules.Catalog catalog,Consumer<RepositorySubmodules.Entry> open,Consumer<String> copy) {
        super(List.of("Submodules · "+catalog.entries().size(),"Enter Open folder · F8 Initialize / Update · parent gitlinks stay explicit"),
            catalog.entries().stream().map(e->e.path().label()+" · target @"+e.targetId()+" · current @"+e.currentId()
                +(e.initialized()?"":" · not checked out")+(e.registered()?"":" · not initialized")+(e.dirty()?" · changes":"")+(e.conflicted()?" · conflicted":"")+" · "+e.url()+"\n").toList(),"",-1,copy);
        this.catalog=catalog;this.open=open;repositoryDirectory=Path.of(URI.create(catalog.context().location().workTree()));
    }
    RepositorySubmodules.Entry entry(){int i=selectedIndex()-2;return i>=0&&i<catalog.entries().size()?catalog.entries().get(i):null;}
    @Override public String qualifier(){return "Submodules";}
    @Override public Path captionPath(){return repositoryDirectory;}
    @Override String status(){return "Submodules · "+positionStatus()+" · Enter Open folder · F8 Initialize / Update";}
    @Override boolean canActivate(){return contextCurrent&&entry()!=null&&entry().initialized();}
    @Override void activate(int row){if(canActivate())open.accept(entry());}
}

final class GitLfsTab extends GitFileTab {
    final RepositoryLfs.Catalog catalog;
    GitLfsTab(RepositoryLfs.Catalog catalog,Consumer<String> copy) {
        super(List.of("Git LFS · "+(catalog.installed()?catalog.version():"not installed"),catalog.message()),
            java.util.stream.Stream.concat(catalog.patterns().stream(),catalog.entries().stream().map(e->e.path().label()+" · "+(e.contentPresent()?"content":"pointer")+" · object "+(e.objectAvailable()?"available":"missing")+" · "+e.size()+" bytes · sha256:"+e.objectId())).map(s->s+"\n").toList(),"",-1,copy);
        this.catalog=catalog;repositoryDirectory=Path.of(URI.create(catalog.context().location().workTree()));
    }
    @Override public String qualifier(){return "Git LFS";}
    @Override public Path captionPath(){return repositoryDirectory;}
    @Override String status(){return "Git LFS · "+positionStatus()+" · pointer / content / object availability · Git → Git LFS";}
}

final class GitChangedTextTab extends GitFileTab {
    final RepositoryChangedText.Page page;private final Consumer<RepositoryChangedText.Hit> open;
    GitChangedTextTab(RepositoryChangedText.Page page,Consumer<RepositoryChangedText.Hit> open,Consumer<String> copy) {
        super(List.of("Changed text: "+GitPath.display(page.request().text()),page.hits().size()+" result(s) · "+page.examined()+" examined"+(page.limited()?" · limit reached":"")+" · Enter Open Diff · Ctrl+F Find"),
            page.hits().stream().map(h->h.objectId().substring(0,12)+" · "+GitPath.display(h.subject())+" · "+GitPath.display(h.author())+" · "+h.date()+"\n").toList(),"",-1,copy);
        this.page=page;this.open=open;repositoryDirectory=Path.of(URI.create(page.request().context().location().workTree()));
    }
    RepositoryChangedText.Hit hit(){int i=selectedIndex()-2;return i>=0&&i<page.hits().size()?page.hits().get(i):null;}
    @Override public String qualifier(){return "Changed text";}
    @Override public Path captionPath(){return repositoryDirectory;}
    @Override String status(){return "Changed text · "+positionStatus()+" · Enter Open Diff"+(page.limited()?" · search limit reached":"");}
    @Override boolean canActivate(){return contextCurrent&&hit()!=null;}
    @Override void activate(int row){if(canActivate())open.accept(hit());}
}

final class GitSignatureTab extends GitFileTab {
    final RepositorySigning.Verification verification;
    GitSignatureTab(RepositorySigning.Verification verification,Consumer<String> copy){
        super(List.of("Signature · "+verification.status(),"Trust: "+verification.trust()),verification.details().stream().map(s->s+"\n").toList(),"",-1,copy);
        this.verification=verification;repositoryDirectory=Path.of(URI.create(verification.target().location().workTree()));
    }
    @Override public String qualifier(){return "Signature";}
    @Override public Path captionPath(){return repositoryDirectory;}
    @Override String status(){return "Native signature verification · trust shown separately · "+positionStatus();}
}
