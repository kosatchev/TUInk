package dev.tuink.project.git;

import java.util.List;

/** Read-only pickaxe search of additions/removals, separate from commit-message search. */
public final class RepositoryChangedText {
    private RepositoryChangedText() {}
    public record Request(RepositoryBranches.Request context,String text,String after,String through,
            GitPath path,int maximumCommits,int maximumResults) {}
    public record Hit(String objectId,String parentId,String subject,String author,String date) {}
    public record Page(Request request,List<Hit> hits,int examined,boolean limited,String version) {
        public Page {hits=List.copyOf(hits);}
    }
    public sealed interface Result permits Ready,Failure {}
    public record Ready(Page page) implements Result {}
    public record Failure(RepositoryService.Problem problem,String message) implements Result {}
}
