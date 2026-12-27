package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
import dev.tuink.project.git.*;
import dev.tuink.workbench.git.GitMergeActions;
import dev.tuink.workbench.git.GitActionDecision;
import dev.tuink.project.git.RepositoryMerge.*;
import java.io.IOException;
import java.util.*;
import java.util.function.*;

/** Operation discovery and preparation use a worker; Result text remains owned by Source. */
final class GitMergeWorkflow implements GitDialogWorkflow, AutoCloseable {
    interface Host extends GitReadController.Host {
        RepositorySnapshot repository(); boolean current(RepositorySnapshot.Location location); boolean writeAvailable();
        Object intent(); boolean sameIntent(Object intent); Conflict selected(); String savedFingerprint(Conflict conflict);
        boolean dirty(Plan plan); void confirm(Plan plan); void write(Plan plan); void commit();
        void show(GitTextTab tab); void open(Conflict conflict); void observed(State state);
        void stop(String id);void details(String id);void modal(boolean open);void warning(String text);void invalidate();Consumer<String> copy();
    }
    private final GitMergeActions actions;private final UiSessionState ui;private final Host host;
    private final GitReadController reads;private long nextRead;private RepositorySnapshot.Location location;private GitDialogs.State form;
    GitMergeWorkflow(RepositoryService service,UiSessionState ui,Host host){this.actions=new GitMergeActions(service);this.ui=ui;this.host=host;this.reads = new GitReadController(ui, host);}
    static boolean form(GitDialogs.State state){return state!=null&&state.mode==GitDialogs.Mode.MERGE;}
    boolean ready(){return reads.ready();}
    private <T> void read(RepositorySnapshot.Location location, GitReadController.Job<T> job, Consumer<T> accept) {
        this.location = location;
        reads.read(location, form, job, accept);
    }
    private void observe(State state){ui.gitMergeState=state;host.observed(state);nextRead=System.nanoTime()+(state.active()?2_000_000_000L:30_000_000_000L);}
    void refresh(){nextRead=0;}
    long nanosUntilWakeup(long now) {
        if (location == null || form != null || reads.busy() || ui.gitWriteBusy) return -1L;
        return nextRead == 0 ? 0L : Math.max(0L, nextRead - now);
    }
    void tick(){
        reads.collect();if(form!=null&&form.busy)form.canStop=ui.gitOperation.canStop();var snapshot=host.repository();if(snapshot==null){if(location!=null){reads.cancel();location=null;ui.gitMergeState=null;}return;}
        if(!snapshot.location().equals(location)){reads.cancel();location=snapshot.location();ui.gitMergeState=null;nextRead=0;}
        long now = System.nanoTime();
        if (nanosUntilWakeup(now) != 0L) return;
        nextRead = now + 30_000_000_000L;
        var captured = location;
        read(captured,token->actions.state(captured,token),this::observe);
    }
    void details(boolean conflicts){
        var snapshot=host.repository();if(snapshot==null)return;var location=snapshot.location();Object intent=host.intent();
        read(location,token->actions.state(location,token),state->{observe(state);if(!host.sameIntent(intent))return;
            if(conflicts)host.show(new GitConflictsTab(state,path->open(path),host.copy()));
            else{var lines=new ArrayList<String>();for(String detail:state.details())lines.add(detail+"\n");lines.add("Continue: "+state.canContinue()+UiSymbols.label(" · Skip: ")+state.canSkip()+UiSymbols.label(" · Abort: ")+state.canAbort()+"\n");
                var tab=new GitFileTab(List.of(state.label(),UiSymbols.label("Actual repository state · F8 → Current operation")),lines,"",-1,host.copy()){@Override public String qualifier(){return "Repository operation";}@Override String status(){return UiSymbols.label("Actual Git metadata · Ctrl+F Find · Ctrl+C Copy");}@Override public java.nio.file.Path captionPath(){return repositoryDirectory;}};tab.repositoryDirectory=java.nio.file.Path.of(java.net.URI.create(location.workTree()));host.show(tab);}
        });
    }
    void open(GitPath path){
        var snapshot=host.repository();if(snapshot==null)return;Object intent=host.intent();var location=snapshot.location();
        read(location,token->actions.conflict(location,path,token),conflict->{observe(conflict.state());if(host.sameIntent(intent))host.open(conflict);});
    }
    void refreshConflict(){var selected=host.selected();if(selected!=null)open(selected.path());}
    void merge(String source){
        var snapshot=host.repository();if(snapshot==null||!host.writeAvailable())return;
        form=new GitDialogs.State(GitDialogs.Mode.MERGE,snapshot.location());form.merge().sourceRef.set(source);form.branch=snapshot.head().label();ui.gitDialog=form;host.modal(true);loadForm();
    }
    private void loadForm(){var owner=form;if(owner==null)return;owner.loading=true;owner.merge().plan=null;owner.error="";
        read(owner.location,token->actions.state(owner.location,token),state->{if(form!=owner)return;observe(state);owner.merge().state=state;owner.loading=false;owner.branch=state.snapshot().head().label();owner.focusRequested=true;});
    }
    @Override public void action(GitDialogs.Action action){
        var owner=form;if(owner==null||ui.gitDialog!=owner)return;
        if(action==GitDialogs.Action.STOP){host.stop(owner.operationId);return;}if(action==GitDialogs.Action.DETAILS){host.details(owner.operationId);return;}
        if(action==GitDialogs.Action.CANCEL){cancel();return;}if(action==GitDialogs.Action.REFRESH){loadForm();return;}
        if(action!=GitDialogs.Action.APPLY||owner.loading||owner.busy)return;
        switch(actions.apply(owner.merge().sourceRef.text(),owner.merge().plan,host::dirty)) {
            case GitActionDecision.Prepare<Plan> ignored -> {
                owner.loading=true;owner.error="";String source=owner.merge().sourceRef.text();
                read(owner.location,token->actions.prepare(owner.location,source,token),plan->{
                    if(form!=owner){plan.close();return;}
                    owner.merge().state=plan.before();owner.merge().plan=plan;owner.loading=false;owner.focusRequested=true;
                });
            }
            case GitActionDecision.Confirm<Plan> confirm -> {form=null;ui.gitDialog=null;host.modal(false);host.confirm(confirm.plan());}
            case GitActionDecision.Write<Plan> write -> host.write(write.plan());
        }
    }
    void control(Action action){
        var snapshot=host.repository();if(snapshot==null||!host.writeAvailable())return;var location=snapshot.location();Object intent=host.intent();
        read(location,token->actions.control(location,action,token),result->{
            if(!host.sameIntent(intent)){result.close();return;}
            switch(result){
                case GitMergeActions.CommitRequired commit -> {observe(commit.state());host.commit();}
                case GitMergeActions.Review review -> host.confirm(review.plan());
            }
        });
    }
    void resolve(Choice choice){resolve(host.selected(),choice);}
    private void resolve(Conflict selected,Choice choice){
        if(selected==null||!host.writeAvailable())return;
        GitMergeActions.Resolution request;
        try{request=actions.resolution(selected,choice,host.savedFingerprint(selected));}
        catch(IOException invalid){host.warning(invalid.getMessage());return;}
        var location=selected.state().snapshot().location();Object intent=host.intent();
        read(location,token->actions.resolve(request,token),plan->{if(host.sameIntent(intent))host.confirm(plan);else plan.close();});
    }
    void resume(Plan plan){
        switch(actions.resume(plan)){
            case GitMergeActions.Start start -> merge(start.source());
            case GitMergeActions.Resolve resolve -> resolve(resolve.conflict(),resolve.choice());
            case GitMergeActions.Control control -> control(control.action());
        }
    }

    @Override public void started(String id){if(form!=null){form.busy=true;form.operationId=id;form.details=true;form.canStop=ui.gitOperation.canStop();}}
    void finished(RepositoryWrite.Result result){if(form!=null){boolean visible=ui.gitDialog==form;form.busy=false;form.loading=false;form.merge().plan=null;if(result.succeeded()||!visible){form=null;if(visible){ui.gitDialog=null;host.modal(false);}}else form.error=result.message();}refresh();}
    @Override public void cancel(){if(form!=null&&form.busy)return;reads.cancel();form=null;ui.gitDialog=null;host.modal(false);}
    @Override public void close(){reads.close();}
}
