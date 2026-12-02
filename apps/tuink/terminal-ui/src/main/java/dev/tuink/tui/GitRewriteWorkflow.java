package dev.tuink.tui;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryRewrite.*;
import java.io.IOException;
import java.util.*;
import java.util.function.Consumer;

/** Retained replay plans; all writes and document decisions use the shared operation owner. */
final class GitRewriteWorkflow implements AutoCloseable {
    interface Host extends GitReadController.Host {
        RepositorySnapshot repository();boolean current(RepositorySnapshot.Location location);boolean writeAvailable();
        Object intent();boolean sameIntent(Object intent);boolean dirty(Plan plan);void confirm(Plan plan);void write(Plan plan);
        void observed(RepositoryMerge.State state);void modal(boolean open);void stop(String id);void details(String id);
        void warning(String text);void invalidate();
    }
    private final RepositoryService service;private final dev.tuink.workbench.git.GitPreparation preparation;
    private final UiSessionState ui;
    private final Host host;
    private final GitReadController reads;
    private GitDialogs.State form;
    GitRewriteWorkflow(RepositoryService service,UiSessionState ui,Host host) {this.service=service;this.preparation=new dev.tuink.workbench.git.GitPreparation(service);this.ui=ui;this.host=host;this.reads = new GitReadController(ui, host);}
    static boolean form(GitDialogs.State s) {return s!=null&&s.mode==GitDialogs.Mode.REWRITE;}
    boolean ready() {return reads.ready();}
    void tick() {
        reads.collect();if(form!=null&&form.busy)form.canStop=ui.gitOperation.canStop();
        if(form!=null&&ui.gitDialog==form&&!form.busy&&!host.current(form.location))cancel();
    }
    private <T> void read(RepositorySnapshot.Location location, GitReadController.Job<T> job, Consumer<T> accept) {
        reads.read(location, form, job, accept);
    }
    private RepositoryBranches.Request context(RepositorySnapshot.Location location,java.util.function.BooleanSupplier token) throws IOException {
        var result=service.status(location.workTree(),token);
        if(!(result instanceof RepositoryService.Ready ready)||!ready.snapshot().location().equals(location))throw new IOException("Repository context changed");
        return new RepositoryBranches.Request(location,ready.snapshot().head());
    }
    private RepositoryMerge.State state(RepositorySnapshot.Location location,java.util.function.BooleanSupplier token) throws IOException {
        var result=service.mergeState(context(location,token),token);
        if(result instanceof RepositoryMerge.StateReady ready)return ready.state();
        throw new IOException(result instanceof RepositoryMerge.Failure failure?failure.message():"Cannot read the native operation");
    }
    private static IOException failure(Object result) {return new IOException(result instanceof Failure f?f.message():"Replay inputs are unavailable");}
    void start(Mode mode,RepositoryRefs.Target target) {
        if(!host.writeAvailable())return;var snapshot=host.repository();if(snapshot==null)return;
        var location=target==null?snapshot.location():target.location();
        form=new GitDialogs.State(GitDialogs.Mode.REWRITE,location);form.rewrite().mode=mode;form.branch=snapshot.head().label();
        form.rewrite().focus=GitDialogs.Target.NAME;
        form.rewrite().context=new RepositoryBranches.Request(location,target==null?snapshot.head():target.head());
        form.rewrite().sourceRef.set(mode.rebase()?target==null?"@{upstream}":target.ref().isEmpty()?target.commitId():target.ref():target==null?"":target.ref().isEmpty()?target.commitId():target.ref());
        ui.gitDialog=form;host.modal(true);if(!form.rewrite().sourceRef.text().isBlank())load(true);
    }
    private void load(boolean preserve) {
        var owner=form;if(owner==null)return;owner.loading=true;owner.error="";owner.rewrite().plan=null;
        if(owner.rewrite().control!=null) {
            read(owner.location,token->{var before=state(owner.location,token);var result=service.rewriteContinuation(before,token);if(result instanceof ContinuationReady ready)return ready.continuation();throw failure(result);},continuation->{
                if(form!=owner)return;owner.rewrite().before=continuation.before();owner.rewrite().messageEditable=continuation.messageEditable();owner.description().set(continuation.message());owner.loading=false;owner.focusRequested=true;owner.branch=continuation.before().snapshot().head().label();host.observed(continuation.before());
            });return;
        }
        var captured=GitRewriteDialog.spec(owner);
        read(owner.location,token->{var context=context(owner.location,token);var spec=new Spec(context,captured.mode(),captured.source(),captured.upstream(),captured.onto(),captured.mainline(),captured.flatten());var result=service.rewriteDraft(spec,token);if(result instanceof DraftReady ready)return ready.draft();throw failure(result);},draft->{
            if(form!=owner)return;GitRewriteDialog.seed(owner,draft,preserve);owner.loading=false;owner.focusRequested=true;owner.branch=draft.before().snapshot().head().label();host.observed(draft.before());
        });
    }
    void control(RepositoryMerge.Action action) {
        if(!host.writeAvailable())return;var snapshot=host.repository();if(snapshot==null)return;
        if(action==RepositoryMerge.Action.CONTINUE) {
            form=new GitDialogs.State(GitDialogs.Mode.REWRITE,snapshot.location());form.rewrite().mode=Mode.REBASE;form.rewrite().control=action;form.branch=snapshot.head().label();ui.gitDialog=form;host.modal(true);load(false);return;
        }
        Object intent=host.intent();var captured=ui.gitMergeState;read(snapshot.location(),token->{var before=state(snapshot.location(),token);if(captured!=null&&!captured.version().equals(before.version()))throw new IOException("The displayed operation changed; Refresh before choosing a control");var result=service.prepareRewriteControl(before,action,"",token);if(result instanceof PlanReady ready)return ready.plan();throw failure(result);},plan->{if(host.sameIntent(intent)) {host.observed(plan.draft().before());host.confirm(plan);} });
    }
    void action(GitDialogs.Action action) {
        var owner=form;if(owner==null||ui.gitDialog!=owner)return;
        if(action==GitDialogs.Action.CANCEL) {cancel();return;}
        if(action==GitDialogs.Action.STOP) {host.stop(owner.operationId);return;}
        if(action==GitDialogs.Action.DETAILS) {host.details(owner.operationId);return;}
        if(owner.loading||owner.busy)return;
        if(action==GitDialogs.Action.REFRESH) {load(true);return;}
        if(action==GitDialogs.Action.MOVE_UP||action==GitDialogs.Action.MOVE_DOWN) {
            if(owner.rewrite().mode!=Mode.INTERACTIVE)return;int at=owner.files.selectedIndex(),to=at+(action==GitDialogs.Action.MOVE_UP?-1:1);
            if(at<0||to<0||to>=owner.rewrite().steps.size())return;var steps=new ArrayList<>(owner.rewrite().steps);Collections.swap(steps,at,to);owner.rewrite().steps=List.copyOf(steps);owner.files=new dev.tuiframe.widget.ListView.State(to,owner.files.firstVisibleIndex());GitRewriteDialog.selected(owner);owner.rewrite().plan=null;return;
        }
        if(action==GitDialogs.Action.AUTOSQUASH) {
            if(owner.rewrite().mode!=Mode.INTERACTIVE||owner.rewrite().draft==null)return;
            try {owner.rewrite().steps=RepositoryRewrite.autosquash(owner.rewrite().draft);GitRewriteDialog.selected(owner);owner.rewrite().plan=null;owner.error="";}catch(IllegalArgumentException invalid) {owner.error=invalid.getMessage();}return;
        }
        if(action!=GitDialogs.Action.APPLY)return;
        if(owner.rewrite().plan!=null&&(owner.rewrite().control==null? !GitRewriteDialog.spec(owner).equals(owner.rewrite().plan.draft().spec())||!owner.rewrite().steps.equals(owner.rewrite().plan.steps()):!owner.description().text().equals(owner.rewrite().plan.message())))owner.rewrite().plan=null;
        if(owner.rewrite().plan!=null) {
            var plan=owner.rewrite().plan;
            if(host.dirty(plan)) {detach();host.confirm(plan);}else host.write(plan);
            return;
        }
        if(owner.rewrite().control==null&&(owner.rewrite().draft==null||!GitRewriteDialog.spec(owner).equals(owner.rewrite().draft.spec()))) {load(true);return;}
        owner.loading=true;owner.error="";var draft=owner.rewrite().draft;var steps=owner.rewrite().steps;var before=owner.rewrite().before;String message=owner.description().text();
        read(owner.location,token->{
            var result=owner.rewrite().control==null?service.prepareRewrite(draft,steps,token):service.prepareRewriteControl(before,owner.rewrite().control,message,token);
            if(result instanceof PlanReady ready)return ready.plan();throw failure(result);
        },plan->{if(form==owner) {owner.rewrite().plan=plan;owner.loading=false;owner.focusRequested=true;} });
    }
    void resume(Plan previous) {
        Object intent=host.intent();read(previous.location(),token->preparation.resumeRewrite(previous,token),plan->{if(host.sameIntent(intent))host.confirm(plan);else plan.close();});
    }
    void started(String id) {if(form!=null) {form.busy=true;form.operationId=id;form.details=true;form.canStop=ui.gitOperation.canStop();} }
    void finished(RepositoryWrite.Result result) {
        if(form==null)return;boolean visible=ui.gitDialog==form;form.busy=false;form.loading=false;form.rewrite().plan=null;
        if(result.succeeded()||!visible) {form=null;if(visible) {ui.gitDialog=null;host.modal(false);}return;}
        form.error=result.message();
        if(result.outcome()==RepositoryStage.Outcome.CHANGED) {
            var owner=form;owner.loading=true;
            read(owner.location,token->state(owner.location,token),actual->{
                if(form!=owner)return;host.observed(actual);owner.loading=false;
                if(actual.active()) {form=null;if(ui.gitDialog==owner){ui.gitDialog=null;host.modal(false);} }
            });
        }
    }
    private void detach() {reads.cancel();form=null;ui.gitDialog=null;host.modal(false);}
    void cancel() {if(form!=null&&form.busy)return;detach();host.invalidate();}
    @Override public void close() {reads.close();}
}
