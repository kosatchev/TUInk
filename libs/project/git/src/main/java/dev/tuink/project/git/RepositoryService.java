package dev.tuink.project.git;

import java.util.Objects;
import java.util.function.BooleanSupplier;

/** Platform-free repository contract. Implementations own filesystem discovery and bounded process execution. */
public interface RepositoryService {
    default RepositorySubmodules.Result submodules(RepositoryBranches.Request context,BooleanSupplier stop){return new RepositorySubmodules.Failure(Problem.COMMAND_FAILED,"Submodules are unavailable");}
    default RepositorySubmodules.Result prepareSubmodule(RepositorySubmodules.Spec spec,BooleanSupplier stop){return new RepositorySubmodules.Failure(Problem.COMMAND_FAILED,"Submodule operations are unavailable");}
    default RepositoryLfs.Result lfs(RepositoryBranches.Request context,BooleanSupplier stop){return new RepositoryLfs.Failure(Problem.COMMAND_FAILED,"Git LFS is unavailable");}
    default RepositoryLfs.Result prepareLfs(RepositoryLfs.Spec spec,BooleanSupplier stop){return new RepositoryLfs.Failure(Problem.COMMAND_FAILED,"Git LFS is unavailable");}
    default RepositorySigning.Result signing(RepositoryBranches.Request context,BooleanSupplier stop){return new RepositorySigning.Failure(Problem.COMMAND_FAILED,"Signing settings are unavailable");}
    default RepositorySigning.Result prepareSigning(RepositorySigning.Spec spec,BooleanSupplier stop){return new RepositorySigning.Failure(Problem.COMMAND_FAILED,"Signing settings are unavailable");}
    default RepositorySigning.Result verifySignature(RepositoryRefs.Target target,BooleanSupplier stop){return new RepositorySigning.Failure(Problem.COMMAND_FAILED,"Signature verification is unavailable");}
    default RepositoryBisectRun.Result prepareBisectRun(RepositoryBisectRun.Spec spec,BooleanSupplier stop){return new RepositoryBisectRun.Failure(Problem.COMMAND_FAILED,"Automatic Bisect is unavailable");}
    default RepositoryChangedText.Result searchChangedText(RepositoryChangedText.Request request,BooleanSupplier stop){return new RepositoryChangedText.Failure(Problem.COMMAND_FAILED,"Changed-text search is unavailable");}
    default RepositoryPatchTransfer.PlanResult preparePatchTransfer(RepositoryPatchTransfer.Spec spec,BooleanSupplier cancelled){return new RepositoryPatchTransfer.Failure(Problem.COMMAND_FAILED,"Patch transfer is unavailable");}
    default RepositoryBisect.StateResult bisectState(RepositoryBranches.Request context,BooleanSupplier cancelled){return new RepositoryBisect.Failure(Problem.COMMAND_FAILED,"Bisect state is unavailable");}
    default RepositoryBisect.PlanResult prepareBisect(RepositoryBisect.Spec spec,BooleanSupplier cancelled){return new RepositoryBisect.Failure(Problem.COMMAND_FAILED,"Bisect is unavailable");}
    default RepositoryIgnore.Result prepareIgnore(RepositoryBranches.Request context,GitPath selected,String rulesFile,BooleanSupplier cancelled){return new RepositoryIgnore.Failure(Problem.COMMAND_FAILED,"Ignore rule preparation is unavailable");}
    default RepositoryWorktrees.CatalogResult worktrees(RepositoryBranches.Request context,BooleanSupplier cancelled){return new RepositoryWorktrees.Failure(Problem.COMMAND_FAILED,"Worktrees are unavailable");}
    default RepositoryWorktrees.PlanResult prepareWorktree(RepositoryWorktrees.Spec spec,BooleanSupplier cancelled){return new RepositoryWorktrees.Failure(Problem.COMMAND_FAILED,"Worktree operation is unavailable");}
    default RepositoryRecovery.CatalogResult reflog(RepositoryBranches.Request context,String ref,int limit,BooleanSupplier cancelled) { return new RepositoryRecovery.Failure(Problem.COMMAND_FAILED,"Reflog is unavailable"); }
    default RepositoryRecovery.PlanResult prepareReset(RepositoryRecovery.Spec spec,BooleanSupplier cancelled) { return new RepositoryRecovery.Failure(Problem.COMMAND_FAILED,"Reset is unavailable"); }
    default RepositoryStash.CatalogResult stashes(RepositoryBranches.Request context,BooleanSupplier cancelled) { return new RepositoryStash.Failure(Problem.COMMAND_FAILED,"Stashes are unavailable"); }
    default RepositoryStash.ViewResult stashView(RepositoryStash.Catalog catalog,RepositoryStash.Entry entry,BooleanSupplier cancelled) { return new RepositoryStash.Failure(Problem.COMMAND_FAILED,"Stash contents are unavailable"); }
    default RepositoryStash.FileResult stashFile(RepositoryStash.FileRequest request,BooleanSupplier cancelled) { return new RepositoryStash.Failure(Problem.COMMAND_FAILED,"Stash Diff is unavailable"); }
    default RepositoryStash.PlanResult prepareStash(RepositoryStash.Selection selection,BooleanSupplier cancelled) { return new RepositoryStash.Failure(Problem.COMMAND_FAILED,"Stash preparation is unavailable"); }
    default RepositoryInspect.DetailsResult details(RepositoryRefs.Target target,BooleanSupplier cancelled) {return new RepositoryInspect.Failure(Problem.COMMAND_FAILED,"Commit details are unavailable");}
    default RepositoryInspect.CompareResult compareTrees(RepositoryInspect.Compare request,BooleanSupplier cancelled) {return new RepositoryInspect.Failure(Problem.COMMAND_FAILED,"Tree comparison is unavailable");}
    default RepositoryInspect.FileResult compareTreeFile(RepositoryInspect.TreeFile request,BooleanSupplier cancelled) {return new RepositoryInspect.Failure(Problem.COMMAND_FAILED,"Tree Diff is unavailable");}
    default RepositoryInspect.BlameResult blame(RepositoryInspect.BlameRequest request,BooleanSupplier cancelled) {return new RepositoryInspect.Failure(Problem.COMMAND_FAILED,"Blame is unavailable");}
    default RepositoryInspect.VersionResult inspectVersion(RepositoryInspect.VersionRequest request,BooleanSupplier cancelled){return new RepositoryInspect.Failure(Problem.COMMAND_FAILED,"Revision is unavailable");}
    /** Read the bounded raw blob at this path in HEAD, without attributes or filters. */
    default RepositoryInspect.HeadFileResult headFile(RepositoryBranches.Request context, GitPath path, BooleanSupplier cancelled) {
        return new RepositoryInspect.Failure(Problem.COMMAND_FAILED, "HEAD file is unavailable");
    }
    Result status(String workingFolderUri, BooleanSupplier cancelled);

    default RepositoryCapabilities.Result capabilities(String workingFolderUri, BooleanSupplier cancelled) {
        return new RepositoryCapabilities.Failure(Problem.COMMAND_FAILED, "Git capability detection is unavailable");
    }

    default RepositoryComparison.Result compare(RepositoryComparison.Request request, BooleanSupplier cancelled) {
        return new RepositoryComparison.Failure(Problem.COMMAND_FAILED, "Repository comparisons are unavailable");
    }
    /** Revalidate saved inputs before navigation; never consult an editor buffer here. */
    default boolean comparisonCurrent(RepositoryComparison.Snapshot snapshot, BooleanSupplier cancelled) { return false; }
    default RepositoryStage.Preparation prepareStage(RepositoryComparison.Request request, RepositoryStage.Action action, BooleanSupplier cancelled) {
        var compared = compare(request, cancelled);
        if (compared instanceof RepositoryComparison.Ready ready)
            return new RepositoryStage.Prepared(new RepositoryStage.Request(request, ready.snapshot().version(), action));
        return new RepositoryStage.Failure(Problem.COMMAND_FAILED, compared instanceof RepositoryComparison.Failure failure ? failure.message() : "Index preparation cancelled");
    }
    default RepositoryStage.Preparation prepareBatch(String folder, RepositoryStage.Action action, BooleanSupplier cancelled) {
        return new RepositoryStage.Failure(Problem.COMMAND_FAILED, "Batch index preparation is unavailable");
    }
    /** Stage the exact saved file only if the index was clean or held its entire previous contents. */
    default RepositoryStage.AutoStageResult stageAfterSave(java.util.Set<String> repositories, String fileUri,
            String savedDigest, long savedSize, byte[] previousBytes, boolean previousExecutable, BooleanSupplier cancelled) {
        return new RepositoryStage.AutoStageFailed("Git auto-stage is unavailable");
    }
    default RepositoryRestore.Preparation prepareRestore(RepositoryComparison.Request file, RepositoryRestore.Source source,
            String objectId, String mode, BooleanSupplier cancelled) {
        return new RepositoryRestore.Failure(Problem.COMMAND_FAILED, "Working file restoration is unavailable");
    }
    default RepositoryRestore.ContentResult restoreContent(RepositoryRestore.Request request, BooleanSupplier cancelled) {
        return new RepositoryRestore.Failure(Problem.COMMAND_FAILED, "Raw Git versions are unavailable");
    }
    default RepositoryPatch.Validation validatePatch(RepositoryPatch.Request request, BooleanSupplier cancelled) {
        return new RepositoryPatch.Validation(false,"Partial changes are unavailable");
    }
    default RepositoryCommit.Result prepareCommit(String folder, BooleanSupplier cancelled) {
        return new RepositoryCommit.Failure(Problem.COMMAND_FAILED, "Commit preparation is unavailable");
    }
    default RepositoryIdentity.Result identity(String folder, RepositoryIdentity.Scope scope, BooleanSupplier cancelled) {
        return new RepositoryIdentity.Failure(Problem.COMMAND_FAILED, "Git identity is unavailable");
    }
    default RepositoryWrite.Result write(RepositoryWrite.Request request, RepositoryOperation.Monitor monitor, BooleanSupplier stopped) {
        return RepositoryWrite.Result.unknown("Repository write is unavailable");
    }
    default RepositoryWrite.Result checkWrite(RepositoryWrite.Request request, String token) {
        return RepositoryWrite.Result.unknown("Repository result verification is unavailable");
    }
    default RepositoryStage.Result stage(RepositoryStage.Request request, BooleanSupplier cancelled) {
        return new RepositoryStage.Failure(Problem.COMMAND_FAILED, "Staging saved files is unavailable");
    }
    default RepositoryStage.Execution stageOperation(RepositoryStage.Request request,
            RepositoryOperation.Monitor monitor, BooleanSupplier stopped) {
        return new RepositoryStage.Execution(stage(request, stopped),
            RepositoryStage.State.unknown("Operation result has not been verified"), stopped.getAsBoolean(), "");
    }
    default RepositoryStage.State stageState(RepositoryStage.Request request, String desiredIndexEntry) {
        return RepositoryStage.State.unknown("Operation result verification is unavailable");
    }
    default RepositoryRefs.Result refPreview(RepositoryRefs.Target target, BooleanSupplier cancelled) {
        return new RepositoryRefs.Failure(Problem.COMMAND_FAILED, "Local ref operations are unavailable");
    }
    default RepositoryBranches.CatalogResult branches(RepositoryBranches.Request request, BooleanSupplier cancelled) {
        return new RepositoryBranches.Failure(Problem.COMMAND_FAILED, "Branch browsing is unavailable");
    }
    default RepositoryBranches.ComparisonResult compareBranches(RepositoryBranches.ComparisonRequest request, BooleanSupplier cancelled) {
        return new RepositoryBranches.Failure(Problem.COMMAND_FAILED, "Branch comparison is unavailable");
    }
    default RepositoryBranches.FileResult compareBranchFile(RepositoryBranches.FileRequest request, BooleanSupplier cancelled) {
        return new RepositoryBranches.Failure(Problem.COMMAND_FAILED, "Branch file comparison is unavailable");
    }
    default RepositoryHistory.PageResult history(RepositoryHistory.PageRequest request, BooleanSupplier cancelled) {
        return new RepositoryHistory.Failure(Problem.COMMAND_FAILED, "Repository history is unavailable");
    }
    default RepositoryHistory.FilesResult commitFiles(RepositoryHistory.CommitRequest request, BooleanSupplier cancelled) {
        return new RepositoryHistory.Failure(Problem.COMMAND_FAILED, "Commit files are unavailable");
    }
    default RepositoryHistory.DiffResult commitDiff(RepositoryHistory.FileRequest request, BooleanSupplier cancelled) {
        return new RepositoryHistory.Failure(Problem.COMMAND_FAILED, "Commit comparisons are unavailable");
    }
    default RepositoryHistory.VersionResult historicalFile(RepositoryHistory.VersionRequest request, BooleanSupplier cancelled) {
        return new RepositoryHistory.Failure(Problem.COMMAND_FAILED, "Historical files are unavailable");
    }
    default RepositoryFileHistory.PageResult fileHistory(RepositoryFileHistory.PageRequest request, BooleanSupplier cancelled) {
        return new RepositoryFileHistory.Failure(Problem.COMMAND_FAILED, "File history is unavailable");
    }
    default RepositoryFileHistory.DiffResult fileHistoryDiff(RepositoryFileHistory.CompareRequest request, BooleanSupplier cancelled) {
        return new RepositoryFileHistory.Failure(Problem.COMMAND_FAILED, "File history comparisons are unavailable");
    }
    default RepositoryFileHistory.ContentResult fileHistoryContent(RepositoryFileHistory.ContentRequest request, BooleanSupplier cancelled) {
        return new RepositoryFileHistory.Failure(Problem.COMMAND_FAILED, "File versions are unavailable");
    }
    default boolean fileHistoryCurrent(RepositoryFileHistory.EntryRequest request, BooleanSupplier cancelled) { return false; }

    default RepositoryDeletedFile.Result deletedFile(RepositoryComparison.Request request, BooleanSupplier cancelled) {
        return new RepositoryDeletedFile.Failure(Problem.COMMAND_FAILED, "Deleted file versions are unavailable");
    }
    default RepositoryDeletedFile.Result restoreDeletedFile(RepositoryDeletedFile.Content content, BooleanSupplier cancelled) {
        return new RepositoryDeletedFile.Failure(Problem.COMMAND_FAILED, "Deleted file restoration is unavailable");
    }

    sealed interface Result permits Ready, NotRepository, Failure, Cancelled {}
    record Ready(RepositorySnapshot snapshot) implements Result { public Ready { Objects.requireNonNull(snapshot); } }
    record NotRepository() implements Result {}
    record Cancelled() implements Result {}
    enum Problem { MISSING_GIT, UNSUPPORTED_GIT, TIMEOUT, OUTPUT_LIMIT, ACCESS, COMMAND_FAILED, INVALID_RESPONSE, CONTEXT_CHANGED }
    record Failure(Problem problem, String message) implements Result {
        public Failure { Objects.requireNonNull(problem); Objects.requireNonNull(message); }
    }
    default RepositoryNetwork.CatalogResult remotes(RepositoryBranches.Request context,BooleanSupplier cancelled){return new RepositoryNetwork.Failure(Problem.COMMAND_FAILED,"Remotes are unavailable");}
    default RepositoryNetwork.PlanResult prepareNetwork(RepositoryNetwork.Selection selection,RepositoryNetwork.Authentication authentication,BooleanSupplier cancelled){return new RepositoryNetwork.Failure(Problem.COMMAND_FAILED,"Network operations are unavailable");}
    default RepositoryWrite.Result networkWrite(RepositoryWrite.Request request,RepositoryNetwork.Authentication authentication,RepositoryOperation.Monitor monitor,BooleanSupplier cancelled){return write(request,monitor,cancelled);}
    default RepositoryWrite.Result checkNetwork(RepositoryWrite.Request request,String token,RepositoryNetwork.Authentication authentication){return checkWrite(request,token);}
    default void networkAuthentication(RepositoryNetwork.Authentication authentication){}
    default java.util.List<String> authenticationTerminalCommand(long prompt){return java.util.List.of();}

    default RepositoryMerge.StateResult mergeState(RepositoryBranches.Request context,BooleanSupplier cancelled){return new RepositoryMerge.Failure(Problem.COMMAND_FAILED,"Git operation state is unavailable");}
    default RepositoryMerge.ConflictResult mergeConflict(RepositoryMerge.State state,GitPath path,BooleanSupplier cancelled){return new RepositoryMerge.Failure(Problem.COMMAND_FAILED,"Conflict versions are unavailable");}
    default RepositoryMerge.PlanResult prepareMerge(RepositoryMerge.State state,String source,BooleanSupplier cancelled){return new RepositoryMerge.Failure(Problem.COMMAND_FAILED,"Merge is unavailable");}
    default RepositoryMerge.PlanResult prepareMergeControl(RepositoryMerge.State state,RepositoryMerge.Action action,BooleanSupplier cancelled){return new RepositoryMerge.Failure(Problem.COMMAND_FAILED,"Operation control is unavailable");}
    default RepositoryMerge.PlanResult prepareResolution(RepositoryMerge.Conflict conflict,RepositoryMerge.Choice choice,BooleanSupplier cancelled){return new RepositoryMerge.Failure(Problem.COMMAND_FAILED,"Conflict resolution is unavailable");}

    default RepositoryRewrite.DraftResult rewriteDraft(RepositoryRewrite.Spec spec,BooleanSupplier cancelled){return new RepositoryRewrite.Failure(Problem.COMMAND_FAILED,"History replay is unavailable");}
    default RepositoryRewrite.PlanResult prepareRewrite(RepositoryRewrite.Draft draft,java.util.List<RepositoryRewrite.Step> steps,BooleanSupplier cancelled){return new RepositoryRewrite.Failure(Problem.COMMAND_FAILED,"History replay is unavailable");}
    default RepositoryRewrite.ContinuationResult rewriteContinuation(RepositoryMerge.State state,BooleanSupplier cancelled){return new RepositoryRewrite.Failure(Problem.COMMAND_FAILED,"Replay continuation is unavailable");}
    default RepositoryRewrite.PlanResult prepareRewriteControl(RepositoryMerge.State state,RepositoryMerge.Action action,String message,BooleanSupplier cancelled){return new RepositoryRewrite.Failure(Problem.COMMAND_FAILED,"Replay continuation is unavailable");}

}
