package dev.tuink.tui;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryRecovery.*;
import dev.tuiframe.widget.DropDown;
import java.io.IOException;
import java.util.*;
import java.util.function.Consumer;

/** Recovery reads use workers; writes and unsaved-document choices keep their common owner. */
final class GitRecoveryWorkflow implements AutoCloseable {
    interface Host extends GitMessageHost {
        RepositorySnapshot repository();boolean current(RepositorySnapshot.Location location);boolean writeAvailable();Object intent();boolean sameIntent(Object intent);
        boolean dirty(Plan plan);void confirm(Plan plan);void write(Plan plan);void show(GitTextTab tab);void updated(GitReflogTab tab,Catalog catalog);void view(RepositoryRefs.Target target);
        void modal(boolean open);void stop(String id);void details(String id);void warning(String text);void invalidate();Consumer<String> copy();
    }
    private final RepositoryService service;private final UiSessionState ui;private final Host host;private final DocumentIoController reads=new DocumentIoController();
    private volatile long nonce;private volatile boolean closed;private GitDialogs.State form;
    GitRecoveryWorkflow(RepositoryService service,UiSessionState ui,Host host) {this.service=service;this.ui=ui;this.host=host;}
    static boolean form(GitDialogs.State s) { return s!=null&&s.mode==GitDialogs.Mode.RECOVERY; }
    boolean ready() { return reads.ready(); }
    @FunctionalInterface private interface Job<T> { T run(long token)throws Exception; }
    private <T> void read(RepositorySnapshot.Location location,Job<T> job,Consumer<T> accept) {
        long token=++nonce;reads.cancelRead();reads.submit(()->{try{return job.run(token);}finally{host.invalidate();}},result->{
            if(closed||token!=nonce||!host.current(location))return;
            if(result.succeeded())accept.accept(result.value());else {String message=result.failure()==null?"Recovery read failed":result.failure().getMessage();MessageRouting.deliver(message,form!=null&&ui.gitDialog==form&&host.dialogVisible(form),text->{form.loading=false;form.error=text;},host::error);}
            host.invalidate();
        });host.invalidate();
    }
    private RepositoryBranches.Request fresh(RepositorySnapshot.Location location,long token)throws IOException {
        var result=service.status(location.workTree(),()->closed||nonce!=token);
        if(result instanceof RepositoryService.Ready ready&&ready.snapshot().location().equals(location))return new RepositoryBranches.Request(location,ready.snapshot().head());throw new IOException("Repository context changed");
    }
    private Catalog catalog(RepositorySnapshot.Location location,String ref,int limit,long token)throws IOException {
        var result=service.reflog(fresh(location,token),ref,limit,()->closed||nonce!=token);if(result instanceof CatalogReady ready)return ready.catalog();throw new IOException(result instanceof Failure failure?failure.message():"Reflog is unavailable");
    }
    void reflog() { if(!ui.gitWriteBusy)open(true,null); }
    void reset(RepositoryRefs.Target target) { if(host.writeAvailable())open(false,target); }
    private void open(boolean reflog,RepositoryRefs.Target target) {
        var snapshot=host.repository();if(snapshot==null)return;var location=target==null?snapshot.location():target.location();
        ++nonce;reads.cancelRead();
        form=new GitDialogs.State(GitDialogs.Mode.RECOVERY,location);form.recoveryReflog=reflog;form.recoveryContext=new RepositoryBranches.Request(location,target==null?snapshot.head():target.head());form.branch=form.recoveryContext.head().label();
        form.name.set(reflog?"HEAD":target==null?"HEAD^":target.commitId());
        if(!reflog)form.refPicker=new DropDown<>(Arrays.stream(Mode.values()).map(m->new DropDown.Option<>(m.name(),m.label())).toList(),Mode.SOFT.name());
        ui.gitDialog=form;host.modal(true);host.invalidate();
        if(!reflog) {var owner=form;owner.loading=true;read(location,token->fresh(location,token),context->{if(form==owner){owner.recoveryContext=context;owner.branch=context.head().label();owner.loading=false;owner.focusRequested=true;}});}

    }
    void more(GitReflogTab tab) { load(tab,true); }
    void refresh(GitReflogTab tab) { load(tab,false); }
    private void load(GitReflogTab tab,boolean older) {
        var captured=tab.catalog;if(older&&(!captured.truncated()||captured.limit()>=5000))return;Object intent=host.intent();int limit=older?Math.min(5000,captured.limit()+200):captured.limit();
        read(captured.snapshot().location(),token->catalog(captured.snapshot().location(),captured.ref(),limit,token),next->{
            if(!host.sameIntent(intent))return;
            if(older&&(next.entries().size()<captured.entries().size()||!next.entries().subList(0,captured.entries().size()).equals(captured.entries()))) {host.warning("Reflog changed; Refresh before loading older entries");return;}
            host.updated(tab,next);
        });
    }
    private Plan prepare(Spec spec,long token)throws IOException { var result=service.prepareReset(spec,()->closed||nonce!=token);if(result instanceof PlanReady ready)return ready.plan();throw new IOException(result instanceof Failure failure?failure.message():"Reset is unavailable"); }
    void action(GitDialogs.Action action) {
        var owner=form;if(owner==null||ui.gitDialog!=owner)return;
        if(action==GitDialogs.Action.CANCEL){cancel();return;}if(action==GitDialogs.Action.STOP){host.stop(owner.operationId);return;}if(action==GitDialogs.Action.DETAILS){host.details(owner.operationId);return;}
        if(owner.loading||owner.busy)return;
        if(action==GitDialogs.Action.REFRESH) {owner.loading=true;owner.recoveryPlan=null;owner.error="";read(owner.location,token->fresh(owner.location,token),context->{if(form==owner){owner.recoveryContext=context;owner.branch=context.head().label();owner.loading=false;owner.focusRequested=true;}});return;}
        if(action!=GitDialogs.Action.APPLY)return;owner.error=owner.validation();if(!owner.error.isEmpty())return;
        if(owner.recoveryReflog) {
            Object intent=host.intent();String ref=owner.name.text();owner.loading=true;
            read(owner.location,token->catalog(owner.location,ref,200,token),catalog->{if(form!=owner)return;form=null;ui.gitDialog=null;host.modal(false);if(host.sameIntent(intent))host.show(new GitReflogTab(catalog,host::view,this::more,host.copy()));});
        } else {
            var spec=GitRecoveryDialog.spec(owner);
            if(owner.recoveryPlan==null||!owner.recoveryPlan.spec().equals(spec)) {owner.loading=true;owner.recoveryPlan=null;read(owner.location,token->prepare(spec,token),plan->{if(form==owner){owner.recoveryPlan=plan;owner.loading=false;owner.focusRequested=true;}});}
            else if(host.dirty(owner.recoveryPlan)) {var plan=owner.recoveryPlan;form=null;ui.gitDialog=null;host.modal(false);host.confirm(plan);}
            else host.write(owner.recoveryPlan);
        }
    }
    void resume(Plan plan) {
        Object intent=host.intent();read(plan.location(),token->{
            var context=fresh(plan.location(),token);
            if(context.head().kind()!=plan.head().kind()||!context.head().name().equals(plan.head().name())||!context.head().objectId().equals(plan.head().objectId()))throw new IOException("HEAD changed while saving; Review Reset again");
            var next=prepare(new Spec(context,plan.spec().mode(),plan.spec().source()),token);if(!next.targetId().equals(plan.targetId()))throw new IOException("Reset target moved while saving; Review again");return next;
        },next->{if(host.sameIntent(intent))host.confirm(next);});
    }
    void started(String id) { if(form!=null){form.busy=true;form.operationId=id;form.details=true;form.canStop=ui.gitOperation.canStop();} }
    void finished(RepositoryWrite.Result result) {
        if(form==null)return;boolean visible=ui.gitDialog==form;form.busy=false;form.loading=false;form.recoveryPlan=null;
        if(result.succeeded()||!visible){form=null;if(visible){ui.gitDialog=null;host.modal(false);}}else form.error=result.message();
    }
    void tick() {reads.collect();if(form!=null){if(form.busy)form.canStop=ui.gitOperation.canStop();else if(!host.current(form.location))cancel();}}
    void cancel() {if(form!=null&&form.busy)return;++nonce;reads.cancelRead();form=null;ui.gitDialog=null;host.modal(false);host.invalidate();}
    @Override public void close() {closed=true;++nonce;reads.close(0);}
}
