package dev.tuink.workbench.git;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import java.io.IOException;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

class GitToolActionsTest {
    private static final RepositorySnapshot.Location LOCATION = new RepositorySnapshot.Location("memory:repo", "memory:git", "memory:git");
    private static final RepositorySnapshot.Head HEAD = new RepositorySnapshot.Head(RepositorySnapshot.HeadKind.BRANCH, "main", "a".repeat(40), "", 0, 0);
    private record Request() implements RepositoryLocal.Request {
        public RepositorySnapshot.Location location() { return LOCATION; }
        public RepositorySnapshot.Head head() { return HEAD; }
        public String label() { return "Tool"; }
        public String target() { return "file"; }
        public boolean changesFiles() { return true; }
        public String beforeDomain() { return "before"; }
        public RepositoryLocal.Lease lease() {
            var state=new RepositoryMerge.State(new RepositorySnapshot(LOCATION,HEAD,List.of(),false),RepositoryMerge.Kind.NONE,"version","metadata","index",List.of(),"","","","",List.of(),List.of());
            return new RepositoryLocal.Lease(state,List.of(),"working",java.util.Map.of(),"config");
        }
    }
    @Test void anOpenDocumentRefusalWinsBeforeAnyDirtyDocumentDecision() {
        var request = new Request();
        var refused = assertInstanceOf(GitToolActions.Refused.class,
            GitToolActions.apply(request, true, true, ignored -> "Document is open", ignored -> {throw new AssertionError();}));
        assertEquals("Document is open", refused.message());
        assertInstanceOf(GitToolActions.Prepare.class,
            GitToolActions.apply(request, false, true, ignored -> {throw new AssertionError();}, ignored -> {throw new AssertionError();}));
        assertInstanceOf(GitToolActions.Confirm.class, GitToolActions.apply(request, true, false, ignored -> "", ignored -> false));
        assertInstanceOf(GitToolActions.Write.class, GitToolActions.apply(request, true, true, ignored -> "", ignored -> false));
    }
    @Test void openingAnOutdatedWorktreeIsRejectedByTheCommonQuery() {
        var queries = new GitToolQueries(new RepositoryService() {
            public Result status(String folder, BooleanSupplier token) { return new Ready(new RepositorySnapshot(LOCATION, HEAD, List.of(), false)); }
            public RepositoryWorktrees.CatalogResult worktrees(RepositoryBranches.Request context, BooleanSupplier token) {
                return new RepositoryWorktrees.CatalogReady(new RepositoryWorktrees.Catalog(new RepositorySnapshot(LOCATION,HEAD,List.of(),false),List.of(),"version"));
            }
        });
        assertThrows(IOException.class, () -> queries.worktree(LOCATION, new RepositoryWorktrees.Entry("memory:linked","a".repeat(40),"topic",false,false,false,"","",false), () -> false));
    }
}
