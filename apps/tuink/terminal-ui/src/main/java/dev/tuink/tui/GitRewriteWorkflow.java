package dev.tuink.tui;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryRewrite.*;
import java.io.IOException;
import java.util.*;
import java.util.function.Consumer;

/** Retained replay plans; all writes and document decisions use the shared operation owner. */
final class GitRewriteWorkflow implements AutoCloseable {
    interface Host extends GitMessageHost {
        RepositorySnapshot repository();boolean current(RepositorySnapshot.Location location);boolean writeAvailable();
        Object intent();boolean sameIntent(Object intent);boolean dirty(Plan plan);void confirm(Plan plan);void write(Plan plan);
        void observed(RepositoryMerge.State state);void modal(boolean open);void stop(String id);void details(String id);
        void warning(String text);void invalidate();
    }
    private final RepositoryService service;
    private final UiSessionState ui;
    private final Host host;
    private final DocumentIoController reads=new DocumentIoController();
    private volatile long nonce;
    private volatile boolean closed;
    private GitDialogs.State form;
    GitRewriteWorkflow(RepositoryService service,UiSessionState ui,Host host) {this.service=service;this.ui=ui;this.host=host;}
    static boolean form(GitDialogs.State s) {return s!=null&&s.mode==GitDialogs.Mode.REWRITE;}
    boolean ready() {return reads.ready();}
    void tick() {
        reads.collect();if(form!=null&&form.busy)form.canStop=ui.gitOperation.canStop();
        if(form!=null&&ui.gitDialog==form&&!form.busy&&!host.current(form.location))cancel();
    }
    @FunctionalInterface private interface Job<T> {T run(long token) throws Exception;}
    private <T> void read(RepositorySnapshot.Location location,Job<T> job,Consumer<T> accept) {
        long token=++nonce;reads.cancelRead();
        reads.submit(()->{try{return job.run(token);}finally{host.invalidate();}},result->{
            if(closed||nonce!=token||!host.current(location))return;
            if(result.succeeded())accept.accept(result.value());else {
                String message=result.failure()==null?"Cannot read replay inputs":result.failure().getMessage();
                MessageRouting.deliver(message,form!=null&&ui.gitDialog==form&&host.dialogVisible(form),text->{form.loading=false;form.error=text;},host::error);
            }
            host.invalidate();
        });host.invalidate();
    }
    private RepositoryBranches.Request context(RepositorySnapshot.Location location,long token) throws IOException {
        var result=service.status(location.workTree(),()->closed||nonce!=token);
        if(!(result instanceof RepositoryService.Ready ready)||!ready.snapshot().location().equals(location))throw new IOException("Repository context changed");
        return new RepositoryBranches.Request(location,ready.snapshot().head());
    }
    private RepositoryMerge.State state(RepositorySnapshot.Location location,long token) throws IOException {
        var result=service.mergeState(context(location,token),()->closed||nonce!=token);
        if(result instanceof RepositoryMerge.StateReady ready)return ready.state();
        throw new IOException(result instanceof RepositoryMerge.Failure failure?failure.message():"Cannot read the native operation");
    }
    private static IOException failure(Object result) {return new IOException(result instanceof Failure f?f.message():"Replay inputs are unavailable");}
    void start(Mode mode,RepositoryRefs.Target target) {
        if(!host.writeAvailable())return;var snapshot=host.repository();if(snapshot==null)return;
        var location=target==null?snapshot.location():target.location();
        form=new GitDialogs.State(GitDialogs.Mode.REWRITE,location);form.rewriteMode=mode;form.branch=snapshot.head().label();
        form.rewriteFocus=GitDialogs.Target.NAME;
        form.rewriteContext=new RepositoryBranches.Request(location,target==null?snapshot.head():target.head());
        form.name.set(mode.rebase()?target==null?"@{upstream}":target.ref().isEmpty()?target.commitId():target.ref():target==null?"":target.ref().isEmpty()?target.commitId():target.ref());
        ui.gitDialog=form;host.modal(true);if(!form.name.text().isBlank())load(true);
    }
    private void load(boolean preserve) {
        var owner=form;if(owner==null)return;owner.loading=true;owner.error="";owner.rewritePlan=null;
        if(owner.rewriteControl!=null) {
            read(owner.location,token->{var before=state(owner.location,token);var result=service.rewriteContinuation(before,()->closed||nonce!=token);if(result instanceof ContinuationReady ready)return ready.continuation();throw failure(result);},continuation->{
                if(form!=owner)return;owner.rewriteBefore=continuation.before();owner.rewriteMessageEditable=continuation.messageEditable();owner.description.set(continuation.message());owner.loading=false;owner.focusRequested=true;owner.branch=continuation.before().snapshot().head().label();host.observed(continuation.before());
            });return;
        }
        var captured=GitRewriteDialog.spec(owner);
        read(owner.location,token->{var context=context(owner.location,token);var spec=new Spec(context,captured.mode(),captured.source(),captured.upstream(),captured.onto(),captured.mainline(),captured.flatten());var result=service.rewriteDraft(spec,()->closed||nonce!=token);if(result instanceof DraftReady ready)return ready.draft();throw failure(result);},draft->{
            if(form!=owner)return;GitRewriteDialog.seed(owner,draft,preserve);owner.loading=false;owner.focusRequested=true;owner.branch=draft.before().snapshot().head().label();host.observed(draft.before());
        });
    }
    void control(RepositoryMerge.Action action) {
        if(!host.writeAvailable())return;var snapshot=host.repository();if(snapshot==null)return;
        if(action==RepositoryMerge.Action.CONTINUE) {
            form=new GitDialogs.State(GitDialogs.Mode.REWRITE,snapshot.location());form.rewriteMode=Mode.REBASE;form.rewriteControl=action;form.branch=snapshot.head().label();ui.gitDialog=form;host.modal(true);load(false);return;
        }
        Object intent=host.intent();var captured=ui.gitMergeState;read(snapshot.location(),token->{var before=state(snapshot.location(),token);if(captured!=null&&!captured.version().equals(before.version()))throw new IOException("The displayed operation changed; Refresh before choosing a control");var result=service.prepareRewriteControl(before,action,"",()->closed||nonce!=token);if(result instanceof PlanReady ready)return ready.plan();throw failure(result);},plan->{if(host.sameIntent(intent)) {host.observed(plan.draft().before());host.confirm(plan);} });
    }
    void action(GitDialogs.Action action) {
        var owner=form;if(owner==null||ui.gitDialog!=owner)return;
        if(action==GitDialogs.Action.CANCEL) {cancel();return;}
        if(action==GitDialogs.Action.STOP) {host.stop(owner.operationId);return;}
        if(action==GitDialogs.Action.DETAILS) {host.details(owner.operationId);return;}
        if(owner.loading||owner.busy)return;
        if(action==GitDialogs.Action.REFRESH) {load(true);return;}
        if(action==GitDialogs.Action.MOVE_UP||action==GitDialogs.Action.MOVE_DOWN) {
            if(owner.rewriteMode!=Mode.INTERACTIVE)return;int at=owner.files.selectedIndex(),to=at+(action==GitDialogs.Action.MOVE_UP?-1:1);
            if(at<0||to<0||to>=owner.rewriteSteps.size())return;var steps=new ArrayList<>(owner.rewriteSteps);Collections.swap(steps,at,to);owner.rewriteSteps=List.copyOf(steps);owner.files=new dev.tuiframe.widget.ListView.State(to,owner.files.firstVisibleIndex());GitRewriteDialog.selected(owner);owner.rewritePlan=null;return;
        }
        if(action==GitDialogs.Action.AUTOSQUASH) {
            if(owner.rewriteMode!=Mode.INTERACTIVE||owner.rewriteDraft==null)return;
            try {owner.rewriteSteps=RepositoryRewrite.autosquash(owner.rewriteDraft);GitRewriteDialog.selected(owner);owner.rewritePlan=null;owner.error="";}catch(IllegalArgumentException invalid) {owner.error=invalid.getMessage();}return;
        }
        if(action!=GitDialogs.Action.APPLY)return;
        if(owner.rewritePlan!=null&&(owner.rewriteControl==null? !GitRewriteDialog.spec(owner).equals(owner.rewritePlan.draft().spec())||!owner.rewriteSteps.equals(owner.rewritePlan.steps()):!owner.description.text().equals(owner.rewritePlan.message())))owner.rewritePlan=null;
        if(owner.rewritePlan!=null) {
            var plan=owner.rewritePlan;
            if(host.dirty(plan)) {detach();host.confirm(plan);}else host.write(plan);
            return;
        }
        if(owner.rewriteControl==null&&(owner.rewriteDraft==null||!GitRewriteDialog.spec(owner).equals(owner.rewriteDraft.spec()))) {load(true);return;}
        owner.loading=true;owner.error="";var draft=owner.rewriteDraft;var steps=owner.rewriteSteps;var before=owner.rewriteBefore;String message=owner.description.text();
        read(owner.location,token->{
            var result=owner.rewriteControl==null?service.prepareRewrite(draft,steps,()->closed||nonce!=token):service.prepareRewriteControl(before,owner.rewriteControl,message,()->closed||nonce!=token);
            if(result instanceof PlanReady ready)return ready.plan();throw failure(result);
        },plan->{if(form==owner) {owner.rewritePlan=plan;owner.loading=false;owner.focusRequested=true;} });
    }
    void resume(Plan previous) {
        Object intent=host.intent();read(previous.location(),token->{
            PlanResult result;
            if(previous.control()!=null) {
                var now=state(previous.location(),token);var before=previous.draft().before();
                if(now.kind()!=before.kind()||!now.originalHead().equals(before.originalHead())||!now.originalRef().equals(before.originalRef())||!now.incoming().equals(before.incoming()))throw new IOException("The native operation changed while saving; Review again");
                result=service.prepareRewriteControl(now,previous.control(),previous.message(),()->closed||nonce!=token);
            } else {
                var context=context(previous.location(),token);if(!context.head().equals(previous.head()))throw new IOException("HEAD changed while saving; build a new plan");
                var spec=previous.draft().spec();var fresh=service.rewriteDraft(new Spec(context,spec.mode(),spec.source(),spec.upstream(),spec.onto(),spec.mainline(),spec.flatten()),()->closed||nonce!=token);
                if(!(fresh instanceof DraftReady ready))throw failure(fresh);var draft=ready.draft();
                if(!draft.sourceId().equals(previous.draft().sourceId())||!draft.upstreamId().equals(previous.draft().upstreamId())||!draft.ontoId().equals(previous.draft().ontoId()))throw new IOException("A replay target changed while saving; build a new plan");
                result=service.prepareRewrite(draft,previous.steps(),()->closed||nonce!=token);
            }
            if(result instanceof PlanReady ready)return ready.plan();throw failure(result);
        },plan->{if(host.sameIntent(intent))host.confirm(plan);});
    }
    void started(String id) {if(form!=null) {form.busy=true;form.operationId=id;form.details=true;form.canStop=ui.gitOperation.canStop();} }
    void finished(RepositoryWrite.Result result) {
        if(form==null)return;boolean visible=ui.gitDialog==form;form.busy=false;form.loading=false;form.rewritePlan=null;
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
    private void detach() {++nonce;reads.cancelRead();form=null;ui.gitDialog=null;host.modal(false);}
    void cancel() {if(form!=null&&form.busy)return;detach();host.invalidate();}
    @Override public void close() {closed=true;++nonce;reads.close(0);}
}
