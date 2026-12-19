package dev.tuink.tui;

import dev.tuink.project.git.RepositoryCommit;
import dev.tuink.project.git.RepositoryLocal;
import dev.tuink.project.git.RepositoryMerge;
import dev.tuink.project.git.RepositoryNetwork;
import dev.tuink.project.git.RepositoryRecovery;
import dev.tuink.project.git.RepositoryRefs;
import dev.tuink.project.git.RepositoryRewrite;
import dev.tuink.project.git.RepositoryStash;
import dev.tuink.project.git.RepositoryWrite;
import java.util.function.Consumer;

/** A form owns input. The original request owns resumption after Save and the write receipt. */
record GitOperationRouter(UiSessionState ui, GitWorkflowController standard, GitNetworkWorkflow network,
        GitMergeWorkflow merge, GitStashWorkflow stash, GitRewriteWorkflow rewrite, GitRecoveryWorkflow recovery,
        GitLocalToolsWorkflow localTools, GitAdvancedWorkflow advanced) {

    GitDialogWorkflow dialog() {
        var state = ui.gitDialog;
        if (GitAdvancedWorkflow.form(state)) return advanced;
        if (GitLocalToolsWorkflow.form(state)) return localTools;
        if (GitRecoveryWorkflow.form(state)) return recovery;
        if (GitRewriteWorkflow.form(state)) return rewrite;
        if (GitStashWorkflow.form(state)) return stash;
        if (GitMergeWorkflow.form(state)) return merge;
        if (GitNetworkWorkflow.networkState(state)) return network;
        return standard;
    }

    void action(GitDialogs.Action action) {
        dialog().action(action);
    }

    void resume(RepositoryWrite.Request request) {
        route(request).resume.run();
    }

    enum Refresh { SAVED, HISTORY, HISTORY_AND_INSPECTIONS }

    Refresh finished(RepositoryWrite.Request request, RepositoryWrite.Result result) {
        var route = route(request);
        // A shared confirmation may have started a specialist's write. Complete it first.
        if (route.owner != standard && route.owner != network && dialog() != route.owner)
            standard.finished(request, result);
        route.finish.accept(result);
        return route.refresh;
    }

    private record Route(GitDialogWorkflow owner, Runnable resume, Consumer<RepositoryWrite.Result> finish,
                         Refresh refresh) {}

    private Route route(RepositoryWrite.Request request) {
        return switch (request) {
            case RepositoryLocal.Request local when GitAdvancedWorkflow.owns(local) ->
                new Route(advanced, () -> advanced.resume(local), advanced::finished, Refresh.SAVED);
            case RepositoryLocal.Request local ->
                new Route(localTools, () -> localTools.resume(local), localTools::finished, Refresh.SAVED);
            case RepositoryRecovery.Plan plan ->
                new Route(recovery, () -> recovery.resume(plan), recovery::finished, Refresh.HISTORY_AND_INSPECTIONS);
            case RepositoryRewrite.Plan plan ->
                new Route(rewrite, () -> rewrite.resume(plan), rewrite::finished, Refresh.HISTORY);
            case RepositoryStash.Plan plan ->
                new Route(stash, () -> stash.resume(plan), result -> stash.finished(plan, result), Refresh.HISTORY);
            case RepositoryMerge.Plan plan ->
                new Route(merge, () -> merge.resume(plan), merge::finished, Refresh.SAVED);
            case RepositoryNetwork.Plan plan ->
                new Route(network, () -> network.resume(plan), result -> network.finished(plan, result), Refresh.HISTORY);
            case RepositoryNetwork.Change change ->
                new Route(network, () -> standard.resumeWrite(change), result -> network.finished(change, result), Refresh.HISTORY);
            case RepositoryNetwork.Creation creation ->
                new Route(network, () -> standard.resumeWrite(creation), result -> network.finished(creation, result), Refresh.SAVED);
            case RepositoryRefs.Change refs ->
                new Route(standard, () -> standard.continueSwitch(refs), result -> standard.finished(refs, result),
                    Refresh.HISTORY_AND_INSPECTIONS);
            default -> new Route(standard, () -> standard.resumeWrite(request), result -> standard.finished(request, result),
                request instanceof RepositoryCommit.Request ? Refresh.HISTORY : Refresh.SAVED);
        };
    }
}
