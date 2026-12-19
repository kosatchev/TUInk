package dev.tuink.tui;

import dev.tuink.project.git.*;
import dev.tuink.workbench.git.GitRecoveryActions;
import dev.tuink.workbench.git.GitActionDecision;
import dev.tuink.project.git.RepositoryRecovery.*;
import dev.tuiframe.widget.DropDown;
import java.util.*;
import java.util.function.Consumer;

/** Recovery reads use workers; writes and unsaved-document choices keep their common owner. */
final class GitRecoveryWorkflow implements GitDialogWorkflow, AutoCloseable {
    interface Host extends GitReadController.Host {
        RepositorySnapshot repository();boolean current(RepositorySnapshot.Location location);boolean writeAvailable();Object intent();boolean sameIntent(Object intent);
        boolean dirty(Plan plan);void confirm(Plan plan);void write(Plan plan);void show(GitTextTab tab);void updated(GitReflogTab tab,Catalog catalog);void view(RepositoryRefs.Target target);
        void modal(boolean open);void stop(String id);void details(String id);void warning(String text);void invalidate();Consumer<String> copy();
    }
    private final GitRecoveryActions actions;private final dev.tuink.workbench.git.GitPreparation preparation;private final UiSessionState ui;private final Host host;private final GitReadController reads;
    private GitDialogs.State form;
    GitRecoveryWorkflow(RepositoryService service,UiSessionState ui,Host host) {this.actions=new GitRecoveryActions(service);this.preparation=new dev.tuink.workbench.git.GitPreparation(service);this.ui=ui;this.host=host;this.reads = new GitReadController(ui, host);}
    static boolean form(GitDialogs.State s) { return s!=null&&s.mode==GitDialogs.Mode.RECOVERY; }
    boolean ready() { return reads.ready(); }
    private <T> void read(RepositorySnapshot.Location location, GitReadController.Job<T> job, Consumer<T> accept) {
        reads.read(location, form, job, accept);
    }
    void reflog() { if(!ui.gitWriteBusy)open(true,null); }
    void reset(RepositoryRefs.Target target) { if(host.writeAvailable())open(false,target); }
    private void open(boolean reflog,RepositoryRefs.Target target) {
        var snapshot=host.repository();if(snapshot==null)return;var location=target==null?snapshot.location():target.location();
        reads.cancel();
        form=new GitDialogs.State(GitDialogs.Mode.RECOVERY,location);form.recovery().reflog=reflog;form.recovery().context=new RepositoryBranches.Request(location,target==null?snapshot.head():target.head());form.branch=form.recovery().context.head().label();
        form.recovery().sourceRef.set(reflog?"HEAD":target==null?"HEAD^":target.commitId());
        if(!reflog)form.refPicker=new DropDown<>(Arrays.stream(Mode.values()).map(m->new DropDown.Option<>(m.name(),m.label())).toList(),Mode.SOFT.name());
        ui.gitDialog=form;host.modal(true);host.invalidate();
        if(!reflog) {var owner=form;owner.loading=true;read(location,token->preparation.context(location,token),context->{if(form==owner){owner.recovery().context=context;owner.branch=context.head().label();owner.loading=false;owner.focusRequested=true;}});}

    }
    void more(GitReflogTab tab) { load(tab,true); }
    void refresh(GitReflogTab tab) { load(tab,false); }
    private void load(GitReflogTab tab,boolean older) {
        var captured=tab.catalog;Object intent=host.intent();
        read(captured.snapshot().location(),token->actions.page(captured,older,token),next->{if(host.sameIntent(intent))host.updated(tab,next);});
    }
    @Override public void action(GitDialogs.Action action) {
        var owner=form;if(owner==null||ui.gitDialog!=owner)return;
        if(action==GitDialogs.Action.CANCEL){cancel();return;}if(action==GitDialogs.Action.STOP){host.stop(owner.operationId);return;}if(action==GitDialogs.Action.DETAILS){host.details(owner.operationId);return;}
        if(owner.loading||owner.busy)return;
        if(action==GitDialogs.Action.REFRESH) {owner.loading=true;owner.recovery().plan=null;owner.error="";read(owner.location,token->preparation.context(owner.location,token),context->{if(form==owner){owner.recovery().context=context;owner.branch=context.head().label();owner.loading=false;owner.focusRequested=true;}});return;}
        if(action!=GitDialogs.Action.APPLY)return;owner.error=owner.validation();if(!owner.error.isEmpty())return;
        if(owner.recovery().reflog) {
            Object intent=host.intent();String ref=owner.recovery().sourceRef.text();owner.loading=true;
            read(owner.location,token->actions.catalog(owner.location,ref,200,token),catalog->{if(form!=owner)return;form=null;ui.gitDialog=null;host.modal(false);if(host.sameIntent(intent))host.show(new GitReflogTab(catalog,host::view,this::more,host.copy()));});
        } else {
            var spec=GitRecoveryDialog.spec(owner);
            switch(actions.apply(spec,owner.recovery().plan,host::dirty)){
                case GitActionDecision.Prepare<Plan> ignored -> {
                    owner.loading=true;owner.recovery().plan=null;
                    read(owner.location,token->actions.prepare(spec,token),plan->{if(form==owner){owner.recovery().plan=plan;owner.loading=false;owner.focusRequested=true;}else plan.close();});
                }
                case GitActionDecision.Confirm<Plan> confirm -> {form=null;ui.gitDialog=null;host.modal(false);host.confirm(confirm.plan());}
                case GitActionDecision.Write<Plan> write -> host.write(write.plan());
            }
        }
    }

    void resume(Plan plan) {
        Object intent=host.intent();read(plan.location(),token->preparation.resumeReset(plan,token),next->{if(host.sameIntent(intent))host.confirm(next);else next.close();});
    }
    @Override public void started(String id) { if(form!=null){form.busy=true;form.operationId=id;form.details=true;form.canStop=ui.gitOperation.canStop();} }
    void finished(RepositoryWrite.Result result) {
        if(form==null)return;boolean visible=ui.gitDialog==form;form.busy=false;form.loading=false;form.recovery().plan=null;
        if(result.succeeded()||!visible){form=null;if(visible){ui.gitDialog=null;host.modal(false);}}else form.error=result.message();
    }
    void tick() {reads.collect();if(form!=null){if(form.busy)form.canStop=ui.gitOperation.canStop();else if(!host.current(form.location))cancel();}}
    @Override public void cancel() {if(form!=null&&form.busy)return;reads.cancel();form=null;ui.gitDialog=null;host.modal(false);host.invalidate();}
    @Override public void close() {reads.close();}
}
