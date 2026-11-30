package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
import dev.tuink.project.git.RepositoryStash;
import java.net.URI;
import java.nio.file.Path;
import java.util.function.Consumer;

/** Stash Index / Working tree / Untracked use the ordinary Unified/Parallel file accordion. */
final class GitStashTab extends GitFilesTab {
    final RepositoryStash.View view;
    GitStashTab(RepositoryStash.View view,Consumer<String> copy) {
        super(GitDiffFiles.stash(view),Path.of(URI.create(view.catalog().snapshot().location().workTree())),copy);this.view=view;
    }
    @Override public String qualifier() { return UiSymbols.label("Stash · ")+view.entry().selector(); }
    @Override String status() { return view.entry().selector()+UiSymbols.label(" · saved Git objects · ")+positionStatus()+UiSymbols.label(" · Enter expand · Ctrl+F Find · Ctrl+C Copy"); }
}
