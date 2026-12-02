package dev.tuink.tui;

import dev.tuink.workbench.concurrent.DocumentIoController;
import dev.tuiframe.text.UiSymbols;
import dev.tuink.editor.command.CommandInvocation;
import dev.tuink.project.git.RepositoryComparison;
import dev.tuink.project.git.RepositoryService;
import dev.tuink.project.git.RepositorySnapshot;
import dev.tuink.project.git.RepositoryStage;
import dev.tuink.project.git.RepositoryRefs;
import dev.tuink.tui.command.TuinkCommand;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** One menu's immutable selection and bounded, cancellable saved-input preparation. */
final class GitSelectionActions implements AutoCloseable {
    record ContentAction(String id, String label, boolean enabled, Runnable run) {}
    static final String MENU_KEY = "git-selection";
    static final String STALE = "Git selection changed; refresh and reopen Actions";

    record Selection(String label, String openLabel, RepositorySnapshot.Location location, BooleanSupplier current,
                     RepositoryComparison.Request file, RepositoryComparison.Snapshot snapshot, Consumer<RepositoryComparison.Snapshot> diff,
                     Runnable open, Runnable mergeBase, RepositoryRefs.Target refTarget, java.util.List<ContentAction> actions) {
        Selection(String label,String openLabel,RepositorySnapshot.Location location,BooleanSupplier current,RepositoryComparison.Request file,RepositoryComparison.Snapshot snapshot,Consumer<RepositoryComparison.Snapshot> diff,Runnable open,Runnable mergeBase,RepositoryRefs.Target refTarget) {
            this(label,openLabel,location,current,file,snapshot,diff,open,mergeBase,refTarget,java.util.List.of());
        }
        Selection(String label,String openLabel,RepositorySnapshot.Location location,BooleanSupplier current,
                  RepositoryComparison.Request file,RepositoryComparison.Snapshot snapshot,Consumer<RepositoryComparison.Snapshot> diff,Runnable open,Runnable mergeBase) {
            this(label,openLabel,location,current,file,snapshot,diff,open,mergeBase,null);
        }
        Selection withRef(RepositoryRefs.Target target) { return new Selection(label,openLabel,location,current,file,snapshot,diff,open,mergeBase,target,actions); }
        Selection withActions(java.util.List<ContentAction> extra) { return new Selection(label,openLabel,location,current,file,snapshot,diff,open,mergeBase,refTarget,java.util.List.copyOf(extra)); }
        Selection {
            actions=java.util.List.copyOf(actions);
            Objects.requireNonNull(label);
            Objects.requireNonNull(openLabel);
            Objects.requireNonNull(current);
            if (file != null) Objects.requireNonNull(diff);
        }
        static Selection file(RepositoryComparison.Request request, BooleanSupplier current,
                              Consumer<RepositoryComparison.Snapshot> open) {
            return new Selection("File: " + request.entry().path().label(), "Open Diff", request.location(), current, request, null, open, null, null);
        }
        static Selection file(RepositoryComparison.Snapshot snapshot, BooleanSupplier current,
                              Consumer<RepositoryComparison.Snapshot> open) {
            var request = snapshot.request();
            return new Selection("File: " + request.entry().path().label(), "Open Diff", request.location(), current, request, snapshot, open, null, null);
        }
        static Selection action(String label, String openLabel, RepositorySnapshot.Location location, BooleanSupplier current,
                                Runnable open, Runnable mergeBase) {
            return new Selection(label, openLabel, location, current, null, null, null, open, mergeBase);
        }
    }

    record Menu(String target, String repository, String status, String token, String openLabel, boolean openEnabled,
                boolean mergeBaseEnabled, boolean stageVisible, boolean stageEnabled, boolean unstageVisible, boolean unstageEnabled,
                RepositoryRefs.Target refTarget, java.util.List<ContentAction> actions) {
        Menu(String target,String repository,String status,String token,String openLabel,boolean openEnabled,boolean mergeBaseEnabled,
             boolean stageVisible,boolean stageEnabled,boolean unstageVisible,boolean unstageEnabled,RepositoryRefs.Target refTarget) {
            this(target,repository,status,token,openLabel,openEnabled,mergeBaseEnabled,stageVisible,stageEnabled,unstageVisible,unstageEnabled,refTarget,java.util.List.of());
        }
        Menu(String target,String repository,String status,String token,String openLabel,boolean openEnabled,boolean mergeBaseEnabled,
             boolean stageVisible,boolean stageEnabled,boolean unstageVisible,boolean unstageEnabled) {
            this(target,repository,status,token,openLabel,openEnabled,mergeBaseEnabled,stageVisible,stageEnabled,unstageVisible,unstageEnabled,null);
        }
        Menu(String target,String repository,String status,String token,String openLabel,boolean openEnabled,boolean mergeBaseEnabled,boolean stageVisible,boolean stageEnabled) {
            this(target,repository,status,token,openLabel,openEnabled,mergeBaseEnabled,stageVisible,stageEnabled,false,false);
        }
        static final Menu EMPTY = new Menu("No Git selection", "", "Select a file, branch or commit", "", "Open Diff", false, false, false, false);
        boolean available() { return !token.isEmpty(); }
        CommandInvocation invocation(TuinkCommand command) {
            return new CommandInvocation(command.id(), Map.of("selection", token));
        }
        CommandInvocation refInvocation(RepositoryRefs.Action action) {
            return new CommandInvocation(TuinkCommand.GIT_REF_ACTION.id(),Map.of("selection",token,"action",action.name()));
        }
    }

    private final RepositoryService service;
    private final Runnable wakeup;
    private final Consumer<String> warning;
    private final DocumentIoController worker;
    private Selection selection;
    private RepositoryComparison.Snapshot prepared;
    private RepositoryStage.Request preparedIndex;
    private record Prepared(RepositoryComparison.Result diff, RepositoryStage.Preparation index) {}
    private AtomicBoolean cancellation;
    private BooleanSupplier executionCurrent = () -> true;
    private long sequence;
    private boolean observingMenu, preparing, executing, expired;
    private String status = "";

    GitSelectionActions(RepositoryService service, Runnable wakeup, Consumer<String> warning) {
        this(service, wakeup, warning, new DocumentIoController());
    }

    GitSelectionActions(RepositoryService service, Runnable wakeup, Consumer<String> warning, DocumentIoController worker) {
        this.service = Objects.requireNonNull(service);
        this.wakeup = Objects.requireNonNull(wakeup);
        this.warning = Objects.requireNonNull(warning);
        this.worker = Objects.requireNonNull(worker);
    }

    void opened(Selection target) {
        discard();
        observingMenu = true;
        selection = target;
        prepared = target == null ? null : target.snapshot();
        preparedIndex = prepared == null ? null : new RepositoryStage.Request(prepared.request(),
            prepared.request().kind() == RepositoryComparison.Kind.STAGED
                ? new RepositoryComparison.Version(prepared.version().head(), prepared.version().index(), "", -2) : prepared.version(),
            prepared.request().kind() == RepositoryComparison.Kind.STAGED ? RepositoryStage.Action.UNSTAGE : RepositoryStage.Action.STAGE);
        sequence++;
    }

    void tick(boolean menuOpen, boolean gitOpen, Supplier<Selection> capture) {
        if (menuOpen && !observingMenu) opened(capture.get());
        if (!menuOpen) {
            observingMenu = false;
            if (!executing) discard();
        }
        if (selection != null && !expired && !selection.current().getAsBoolean()) revoke(STALE);
        if (executing && !executionCurrent.getAsBoolean()) discard();
        worker.collect();
        if (gitOpen && selection != null && !expired && !preparing && !executing
                && selection.file() != null && prepared == null && preparedIndex == null && status.isEmpty()) prepare();
    }

    Menu menu() {
        if (selection == null) return Menu.EMPTY;
        boolean current = !expired && selection.current().getAsBoolean() && !executing;
        boolean enabled = current && (selection.file() == null ? selection.open() != null : prepared != null);
        String text = expired ? status : preparing ? UiSymbols.label("Reading saved inputs…") : status;
        String repository = selection.location() == null ? "Local history" : "Repository: "
            + dev.tuink.project.git.GitPath.display(java.nio.file.Path.of(java.net.URI.create(selection.location().workTree())).toString());
        return new Menu(selection.label(), repository, text, Long.toString(sequence), selection.openLabel(),
            enabled, current && selection.mergeBase() != null,
            selection.file() != null && selection.file().kind() == RepositoryComparison.Kind.UNSTAGED,
            current && preparedIndex != null && preparedIndex.action() == RepositoryStage.Action.STAGE && preparedIndex.applicable(),
            selection.file() != null && selection.file().kind() == RepositoryComparison.Kind.STAGED,
            current && preparedIndex != null && preparedIndex.action() == RepositoryStage.Action.UNSTAGE && preparedIndex.applicable(),current?selection.refTarget():null, current?selection.actions():java.util.List.of());
    }

    boolean ready() { return worker.ready(); }

    RepositoryRefs.Target refTarget(CommandInvocation invocation) {
        if(selection==null||expired||executing||!selection.current().getAsBoolean()
                ||!Long.toString(sequence).equals(invocation.argument("selection").orElse(""))) { warning.accept(STALE);return null; }
        var target=selection.refTarget();discard();return target;
    }

    void content(CommandInvocation invocation) {
        if (selection == null || expired || executing || !selection.current().getAsBoolean()
                || !Long.toString(sequence).equals(invocation.argument("selection").orElse(""))) { warning.accept(STALE); return; }
        var action = selection.actions().stream().filter(a -> a.id().equals(invocation.argument("action").orElse(""))).findFirst().orElse(null);
        if (action == null || !action.enabled()) { warning.accept("Select a complete hunk or text range within one file and side"); return; }
        discard(); action.run().run();
    }

    /** Transfer authority to a non-cancellable write owner before closing/discarding this menu. */
    RepositoryStage.Request stage(CommandInvocation invocation) {
        if (selection == null || !Long.toString(sequence).equals(invocation.argument("selection").orElse(""))
                || expired || executing || !selection.current().getAsBoolean()) {
            warning.accept(STALE); return null;
        }
        if (preparedIndex == null || preparing || !preparedIndex.applicable()) {
            warning.accept("Select an unstaged existing file and wait for its saved inputs"); return null;
        }
        var request = preparedIndex;
        discard();
        return request;
    }

    void execute(TuinkCommand command, CommandInvocation invocation, BooleanSupplier currentIntent) {
        Selection captured = selection;
        if (captured == null || !Long.toString(sequence).equals(invocation.argument("selection").orElse(""))
                || expired || executing || !captured.current().getAsBoolean()) {
            warning.accept(STALE);
            return;
        }
        if (command == TuinkCommand.GIT_SELECTION_MERGE_BASE) {
            if (captured.mergeBase() != null) captured.mergeBase().run();
            return;
        }
        if (captured.file() == null) {
            if (captured.open() != null) captured.open().run();
            return;
        }
        if (prepared == null || preparing) {
            warning.accept(status.isEmpty() ? "Wait for saved inputs before opening Diff" : status);
            return;
        }
        long token = sequence;
        RepositoryComparison.Snapshot snapshot = prepared;
        executing = true;
        executionCurrent = Objects.requireNonNull(currentIntent);
        AtomicBoolean cancelled = cancellation = new AtomicBoolean();
        worker.submit(() -> {
            try {
                return service.comparisonCurrent(snapshot, cancelled::get);
            } finally { wakeup.run(); }
        }, result -> {
            if (token != sequence || selection != captured) return;
            executing = false;
            if (!executionCurrent.getAsBoolean()) { discard(); return; }
            if (!result.succeeded() || !Boolean.TRUE.equals(result.value()) || !captured.current().getAsBoolean()) {
                revoke(STALE);
                warning.accept(STALE);
                return;
            }
            discard();
            captured.diff().accept(snapshot);
        });
    }

    private void prepare() {
        Selection captured = selection;
        long token = sequence;
        AtomicBoolean cancelled = cancellation = new AtomicBoolean();
        preparing = true;
        worker.submit(() -> {
            try {
                var diff = service.compare(captured.file(), cancelled::get);
                var action = captured.file().kind() == RepositoryComparison.Kind.STAGED ? RepositoryStage.Action.UNSTAGE : RepositoryStage.Action.STAGE;
                return new Prepared(diff, service.prepareStage(captured.file(), action, cancelled::get));
            }
            finally { wakeup.run(); }
        }, result -> {
            if (token != sequence || selection != captured) return;
            preparing = false;
            if (!captured.current().getAsBoolean()) { revoke(STALE); return; }
            if (!result.succeeded()) { revoke("Cannot read saved inputs; refresh and reopen Actions"); return; }
            var value = result.value();
            if (value.diff() instanceof RepositoryComparison.Ready ready) prepared = ready.snapshot();
            if (value.index() instanceof RepositoryStage.Prepared ready) preparedIndex = ready.request();
            if (prepared == null && value.diff() instanceof RepositoryComparison.Failure failed) status = failed.message();
            else if (preparedIndex == null && value.index() instanceof RepositoryStage.Failure failed) status = failed.message();
            if (prepared == null && preparedIndex == null && status.isEmpty()) revoke("Reading saved inputs was cancelled; reopen Actions");
        });
    }

    private void revoke(String reason) {
        cancel();
        prepared = null; preparedIndex = null;
        preparing = executing = false;
        expired = true;
        status = reason;
    }

    private void cancel() {
        if (cancellation != null) cancellation.set(true);
        cancellation = null;
        worker.cancelRead();
    }

    private void discard() {
        cancel();
        selection = null;
        prepared = null; preparedIndex = null;
        preparing = executing = expired = false;
        executionCurrent = () -> true;
        status = "";
    }

    @Override public void close() {
        discard();
        worker.close(0);
    }
}
