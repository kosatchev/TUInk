package dev.tuink.workbench.git;

import dev.tuink.project.git.*;
import java.util.function.Predicate;

/** Common write classification; file matching remains the storage adapter's responsibility. */
public record GitWriteIntent(RepositoryWrite.Request request, boolean changesFiles, boolean reconcileBuffers, RepositoryStage.Request file) {
    public static GitWriteIntent of(RepositoryWrite.Request request) {
        RepositoryStage.Request file = request instanceof RepositoryPatch.Request patch ? patch.indexRequest()
            : request instanceof RepositoryRestore.Request restore ? new RepositoryStage.Request(restore.comparison(), restore.version()) : null;
        boolean changes = changesFiles(request);
        return new GitWriteIntent(request, changes, changes || request instanceof RepositoryMerge.Plan, file);
    }
    public boolean dirty(Predicate<RepositoryStage.Request> fileDirty, Predicate<RepositoryWrite.Request> repositoryDirty) {
        return reconcileBuffers && (file != null ? fileDirty.test(file) : repositoryDirty.test(request));
    }
    public static boolean changesFiles(RepositoryWrite.Request request) {
        return request instanceof RepositoryLocal.Request local && local.changesFiles()
            || request instanceof RepositoryRecovery.Plan recovery && recovery.changesFiles()
            || request instanceof RepositoryRewrite.Plan
            || request instanceof RepositoryRefs.Change refs && refs.changesFiles()
            || request instanceof RepositoryRestore.Request
            || request instanceof RepositoryPatch.Request patch && patch.action() == RepositoryPatch.Action.RESTORE
            || request instanceof RepositoryNetwork.Plan network && network.changesFiles()
            || request instanceof RepositoryMerge.Plan merge && merge.changesFiles()
            || request instanceof RepositoryStash.Plan stash && stash.changesFiles();
    }
    public static boolean stageNeedsDecision(RepositoryStage.Request request, boolean explicitlySaved, Predicate<RepositoryStage.Request> dirty) {
        return !explicitlySaved && request.action() == RepositoryStage.Action.STAGE && dirty.test(request);
    }
}
