package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
import dev.tuink.project.git.*;
import java.net.URI;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Consumer;

/** Local tools retain native identities while sharing ordinary text and Diff interactions. */
final class GitWorktreesTab extends GitFileTab {
    final RepositoryWorktrees.Catalog catalog;
    private final Consumer<RepositoryWorktrees.Entry> open;
    GitWorktreesTab(RepositoryWorktrees.Catalog catalog,Consumer<RepositoryWorktrees.Entry> open,Consumer<String> copy) {
        super(List.of(UiSymbols.label("Worktrees · ")+catalog.entries().size(),UiSymbols.label("Enter Open folder · F8 Actions for selection · Ctrl+F Find")),
            catalog.entries().stream().map(e->line(e)+"\n").toList(),"",-1,copy);
        this.catalog=catalog;this.open=open;repositoryDirectory=Path.of(URI.create(catalog.snapshot().location().workTree()));
    }
    private static String line(RepositoryWorktrees.Entry e) {
        return GitPath.display(Path.of(URI.create(e.directory())).toString())+UiSymbols.label(" · ")+GitPath.display(e.branch().isEmpty()?"detached":e.branch())
            +UiSymbols.label(" · @")+e.objectId()+ (e.main()?UiSymbols.label(" · main"):"")+(e.bare()?UiSymbols.label(" · bare"):"")+(e.missing()?UiSymbols.label(" · missing"):"")
            +(e.locked()?UiSymbols.label(" · locked: ")+GitPath.display(e.lockReason()):"")+(e.prunableReason().isEmpty()?"":UiSymbols.label(" · prunable: ")+GitPath.display(e.prunableReason()));
    }
    RepositoryWorktrees.Entry entry(){int i=selectedIndex()-2;return i>=0&&i<catalog.entries().size()?catalog.entries().get(i):null;}
    @Override public String qualifier(){return "Worktrees";}
    @Override boolean canActivate(){var e=entry();return contextCurrent&&e!=null&&!e.bare()&&!e.missing();}
    @Override void activate(int row){if(canActivate())open.accept(entry());}
    @Override String status(){return UiSymbols.label("Worktrees snapshot · ")+positionStatus()+UiSymbols.label(" · Enter Open folder · F8 actions");}
}

final class GitBisectTab extends GitFileTab {
    final RepositoryBisect.State state;
    GitBisectTab(RepositoryBisect.State state,Consumer<String> copy) {
        super(List.of("Manual Bisect", UiSymbols.label("Git → Bisect: Good / Bad / Skip / Reset · Ctrl+F Find")),state.details().stream().map(v->v+"\n").toList(),"",-1,copy);
        this.state=state;repositoryDirectory=Path.of(URI.create(state.operation().snapshot().location().workTree()));
    }
    @Override public String qualifier(){return "Bisect";}
    @Override String status(){return UiSymbols.label("Manual Bisect · ")+(state.active()?state.found().isEmpty()?"test the current candidate":"first bad commit found":"inactive")+UiSymbols.label(" · ")+positionStatus();}
}

final class GitPatchTransferTab extends GitFilesTab {
    final RepositoryPatchTransfer.Plan plan;
    GitPatchTransferTab(RepositoryPatchTransfer.Plan plan,Consumer<String> copy) {
        super(new GitDiffFiles(List.of(plan.label()+UiSymbols.label(" · ")+plan.spec().scope(),
            GitPath.display(Path.of(URI.create(plan.spec().file())).toString()),
            plan.commitCount()>0?plan.commitCount()+UiSymbols.label(" commits · F8 Apply / Export / Commit messages"):"F8 Apply / Export reviewed patch"),
            plan.files().stream().map(f->(GitDiffFiles.Input)new GitDiffFiles.Direct(f)).toList()),
            Path.of(URI.create(plan.location().workTree())),copy);this.plan=plan;
    }
    @Override public String qualifier(){return "Patch preview";}
    @Override String status(){return files.status(selectedIndex())+UiSymbols.label(" · F8 ")+plan.label();}
}
