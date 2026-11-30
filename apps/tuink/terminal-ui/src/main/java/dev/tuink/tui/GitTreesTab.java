package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
import dev.tuink.project.git.RepositoryInspect;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.*;
import dev.tuiframe.widget.WidgetStyleRole;
import java.nio.file.Path;
import java.net.URI;
import java.util.List;
import java.util.function.Consumer;

/** Whole immutable trees use the ordinary expandable file Diff and shared text interactions. */
final class GitTreesTab extends GitFilesTab {
    final RepositoryInspect.Trees comparison;
    GitTreesTab(RepositoryInspect.Trees comparison,Consumer<String> copy){
        super(GitDiffFiles.trees(comparison),Path.of(URI.create(comparison.request().context().location().workTree())),copy);
        this.comparison=comparison;
    }
    @Override public String qualifier(){return UiSymbols.label("Trees · " + comparison.label());}
    @Override String status(){return UiSymbols.label(comparison.label() + " · committed trees · ")+positionStatus()+UiSymbols.label(" · Enter expand · Ctrl+F Find · Ctrl+C Copy");}
}
