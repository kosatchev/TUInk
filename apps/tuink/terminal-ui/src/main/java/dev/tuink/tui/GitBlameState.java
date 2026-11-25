package dev.tuink.tui;

import dev.tuink.project.git.RepositoryInspect;
import dev.tuink.project.git.RepositoryBranches;
import dev.tuiframe.geometry.Rect;

/** One Source view's optional authorship; stale rows are never painted against a newer revision. */
final class GitBlameState {
    boolean enabled,loading;
    long revision=-1;
    RepositoryBranches.Request context;
    RepositoryInspect.Blame data;
    String problem="";
    Rect bounds=new Rect(0,0,0,0);
}
