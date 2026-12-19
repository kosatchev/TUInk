package dev.tuink.tui;

import dev.tuink.project.git.GitPath;
import dev.tuink.project.git.RepositoryMerge;
import dev.tuink.project.git.RepositoryNetwork;
import dev.tuink.project.git.RepositoryPatchTransfer;
import dev.tuink.project.git.RepositoryService;
import dev.tuink.project.git.RepositorySnapshot;
import dev.tuink.project.git.RepositoryStage;
import dev.tuink.project.git.RepositoryWrite;
import dev.tuink.workbench.git.RepositoryCoordinator;
import dev.tuink.workbench.git.RepositoryOperationSession;
import dev.tuink.workbench.jvm.git.GitDocumentWorkflow;
import java.net.URI;
import java.nio.file.Path;
import java.util.Objects;

/** Window-side lifetime of a journal entry, including receipts from Check result. */
final class GitOperationController {
    interface Host {
        boolean windowOpen();
        Path fileHistoryPath();
        void invalidateSavedViews(RepositorySnapshot.Location location);
        void refreshNotes();
        void changed();
    }

    private final GitOperationRouter workflows;
    private final UiSessionState ui;
    private final RepositoryOperationSession journal;
    private final GitDocumentWorkflow<WindowTab> documents;
    private final RepositoryCoordinator repository;
    private final RepositoryCoordinator fileHistory;
    private final TerminalEditorApp.SessionContext workspace;
    private final WindowUiController window;
    private final Host host;

    private record Origin(long project, WindowTab presentation, boolean folderOwned) {}
    private Origin origin;

    GitOperationController(GitOperationRouter workflows, RepositoryOperationSession journal,
            GitDocumentWorkflow<WindowTab> documents, RepositoryCoordinator repository,
            RepositoryCoordinator fileHistory, TerminalEditorApp.SessionContext workspace,
            WindowUiController window, Host host) {
        this.workflows = workflows;
        this.ui = workflows.ui();
        this.journal = journal;
        this.documents = documents;
        this.repository = repository;
        this.fileHistory = fileHistory;
        this.workspace = workspace;
        this.window = window;
        this.host = host;
    }

    RepositoryOperationSession.Run startWrite(RepositoryWrite.Request request) {
        var run = start(request);
        workflows.dialog().started(run.id());
        return run;
    }

    RepositoryOperationSession.Run startStage(RepositoryStage.Request request) {
        return start(request);
    }

    private RepositoryOperationSession.Run start(RepositoryWrite.Request request) {
        var captured = new Origin(ui.project.generation(), workspace.activePresentation(),
            ui.project.root() != null && observes(repository, request.location()));
        var run = journal.start(request, ui.gitPreferences.logKiB() * 1024);
        origin = captured;
        return run;
    }

    boolean inContext() {
        var run = journal.current();
        if (run == null || origin == null) return false;
        if (run.operation() instanceof RepositoryNetwork.Creation creation)
            return origin.project == ui.project.generation()
                || Objects.equals(ui.project.root(), Path.of(URI.create(creation.directory())));
        if (!host.windowOpen() || origin.project != ui.project.generation()) return false;
        var active = workspace.activePresentation();
        if (active == origin.presentation || detailsOf(active, run) || origin.folderOwned) return true;
        var location = run.operation().location();
        if (active instanceof GitCapabilitiesTab report) return location.equals(report.repositoryLocation);
        Path path = host.fileHistoryPath();
        return path != null && path.startsWith(workTree(location));
    }

    void finished(RepositoryOperationSession.Run run, RepositoryWrite.Result result) {
        var request = run.operation();
        if (inContext()) refreshSavedViews(request.location());

        var refresh = workflows.finished(request, result);
        if (refresh != GitOperationRouter.Refresh.SAVED) {
            ui.sidebar.branches.requestCatalog();
            ui.sidebar.history.reload();
        }
        announce(run, result);
        if (refresh == GitOperationRouter.Refresh.HISTORY_AND_INSPECTIONS)
            invalidateInspections(workTree(request.location()));

        // Reconcile the original documents even if the user has left the originating view.
        documents.written(request, () -> {
            if (inContext() && (origin.folderOwned || ui.project.root() == null)) host.refreshNotes();
        });
        workflows.merge().refresh();
        workflows.stash().refresh();
        if (interruptedSeries(request, result)) {
            if (ui.gitDialog != null && !ui.gitDialog.busy) workflows.dialog().cancel();
            workflows.merge().details(true);
        }
        host.changed();
    }

    private void refreshSavedViews(RepositorySnapshot.Location location) {
        if (origin.folderOwned || affected(repository, location)) repository.refreshAfterWrite();
        if (affected(fileHistory, location)) fileHistory.refreshAfterWrite();
        host.invalidateSavedViews(location);
    }

    private static boolean affected(RepositoryCoordinator coordinator, RepositorySnapshot.Location location) {
        var folder = coordinator.observation().workingFolder();
        return observes(coordinator, location)
            || folder != null && Path.of(URI.create(folder)).startsWith(workTree(location));
    }

    private static boolean observes(RepositoryCoordinator coordinator, RepositorySnapshot.Location location) {
        return coordinator.observation().result() instanceof RepositoryService.Ready ready
            && ready.snapshot().location().equals(location);
    }

    private static Path workTree(RepositorySnapshot.Location location) {
        return Path.of(URI.create(location.workTree()));
    }

    private static boolean detailsOf(WindowTab active, RepositoryOperationSession.Run run) {
        return active instanceof GitOperationTab details && details.operationId.equals(run.id());
    }

    private void announce(RepositoryOperationSession.Run run, RepositoryWrite.Result result) {
        var active = workspace.activePresentation();
        boolean details = detailsOf(active, run);
        if (result.succeeded() && !result.stopped()) {
            if (inContext() && (active == origin.presentation || details)) window.notice().info(journal.view().message());
            return;
        }
        var form = ui.gitDialog;
        if (details || window.modalState().isGitDialog() && form != null
                && run.id().equals(form.operationId) && !form.error.isEmpty()) return;
        String path = GitPath.display(workTree(run.operation().location()).toString());
        window.notice().error(run.operation().label() + ": " + journal.view().message() + " (" + path + ")");
    }

    private void invalidateInspections(Path root) {
        for (var view : workspace.presentations()) {
            if (view instanceof GitTextTab text && !(text instanceof GitOperationTab)
                    && text.repositoryDirectory != null && text.repositoryDirectory.startsWith(root)) {
                text.repositoryInvalidated = true;
                text.contextCurrent = false;
            }
        }
    }

    static boolean interruptedSeries(RepositoryWrite.Request request, RepositoryWrite.Result result) {
        if (result.succeeded() || result.outcome() != RepositoryStage.Outcome.CHANGED) return false;
        return switch (request) {
            case RepositoryPatchTransfer.Plan patch -> patch.spec().action() == RepositoryPatchTransfer.Action.APPLY_SERIES;
            case RepositoryMerge.Plan merge -> merge.before().kind() == RepositoryMerge.Kind.AM
                && (merge.action() == RepositoryMerge.Action.CONTINUE || merge.action() == RepositoryMerge.Action.SKIP);
            default -> false;
        };
    }
}
