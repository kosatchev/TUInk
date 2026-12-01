package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryMerge.*;
import java.io.IOException;
import java.util.*;
import java.util.function.*;

/** Operation discovery and preparation use a worker; Result text remains owned by Source. */
final class GitMergeWorkflow implements AutoCloseable {
    interface Host extends GitMessageHost {
        RepositorySnapshot repository(); boolean current(RepositorySnapshot.Location location); boolean writeAvailable();
        Object intent(); boolean sameIntent(Object intent); Conflict selected(); String savedFingerprint(Conflict conflict);
        boolean dirty(Plan plan); void confirm(Plan plan); void write(Plan plan); void commit();
        void show(GitTextTab tab); void open(Conflict conflict); void observed(State state);
        void stop(String id);void details(String id);void modal(boolean open);void warning(String text);void invalidate();Consumer<String> copy();
    }
    private final RepositoryService service;private final UiSessionState ui;private final Host host;
    private final DocumentIoController reads=new DocumentIoController();private volatile long nonce;private volatile boolean closed;
    private long nextRead;private RepositorySnapshot.Location location;private GitDialogs.State form;
    GitMergeWorkflow(RepositoryService service,UiSessionState ui,Host host){this.service=service;this.ui=ui;this.host=host;}
    static boolean form(GitDialogs.State state){return state!=null&&state.mode==GitDialogs.Mode.MERGE;}
    boolean ready(){return reads.ready();}
    private State state(RepositorySnapshot.Location location,long token)throws IOException{
        var observed=service.status(location.workTree(),()->closed||nonce!=token);
        if(!(observed instanceof RepositoryService.Ready ready)||!ready.snapshot().location().equals(location))throw new IOException("Repository context changed");
        var result=service.mergeState(new RepositoryBranches.Request(location,ready.snapshot().head()),()->closed||nonce!=token);
        if(result instanceof StateReady readyState)return readyState.state();throw new IOException(result instanceof Failure failure?failure.message():"Cannot read Git operation");
    }
    private <T> void read(RepositorySnapshot.Location location,Job<T> job,Consumer<T> accept){
        this.location=location;long token=++nonce;reads.cancelRead();reads.submit(()->{try{return job.run(token);}finally{host.invalidate();}},result->{
            if(closed||token!=nonce||!host.current(location))return;
            if(result.succeeded())accept.accept(result.value());else{MessageRouting.deliver(result.failure()==null?"Git read failed":result.failure().getMessage(),form!=null&&ui.gitDialog==form&&host.dialogVisible(form),message->{form.loading=false;form.error=message;},host::error);}
            host.invalidate();
        });host.invalidate();
    }
    @FunctionalInterface private interface Job<T>{T run(long token)throws Exception;}
    private void observe(State state){ui.gitMergeState=state;host.observed(state);nextRead=System.nanoTime()+(state.active()?2_000_000_000L:30_000_000_000L);}
    void refresh(){nextRead=0;}
    void tick(){
        reads.collect();if(form!=null&&form.busy)form.canStop=ui.gitOperation.canStop();var snapshot=host.repository();if(snapshot==null){if(location!=null){++nonce;reads.cancelRead();location=null;ui.gitMergeState=null;}return;}
        if(!snapshot.location().equals(location)){++nonce;reads.cancelRead();location=snapshot.location();ui.gitMergeState=null;nextRead=0;}
        if(form!=null||reads.busy()||ui.gitWriteBusy||System.nanoTime()<nextRead)return;nextRead=System.nanoTime()+30_000_000_000L;var captured=location;
        read(captured,token->state(captured,token),this::observe);
    }
    void details(boolean conflicts){
        var snapshot=host.repository();if(snapshot==null)return;var location=snapshot.location();Object intent=host.intent();
        read(location,token->state(location,token),state->{observe(state);if(!host.sameIntent(intent))return;
            if(conflicts)host.show(new GitConflictsTab(state,path->open(path),host.copy()));
            else{var lines=new ArrayList<String>();for(String detail:state.details())lines.add(detail+"\n");lines.add("Continue: "+state.canContinue()+UiSymbols.label(" · Skip: ")+state.canSkip()+UiSymbols.label(" · Abort: ")+state.canAbort()+"\n");
                var tab=new GitFileTab(List.of(state.label(),UiSymbols.label("Actual repository state · F8 → Current operation")),lines,"",-1,host.copy()){@Override public String qualifier(){return "Repository operation";}@Override String status(){return UiSymbols.label("Actual Git metadata · Ctrl+F Find · Ctrl+C Copy");}@Override public java.nio.file.Path captionPath(){return repositoryDirectory;}};tab.repositoryDirectory=java.nio.file.Path.of(java.net.URI.create(location.workTree()));host.show(tab);}
        });
    }
    void open(GitPath path){
        var snapshot=host.repository();if(snapshot==null)return;Object intent=host.intent();var location=snapshot.location();
        read(location,token->{var state=state(location,token);var result=service.mergeConflict(state,path,()->closed||nonce!=token);if(result instanceof ConflictReady ready)return ready.conflict();throw new IOException(result instanceof Failure failure?failure.message():"Conflict is unavailable");},conflict->{observe(conflict.state());if(host.sameIntent(intent))host.open(conflict);});
    }
    void refreshConflict(){var selected=host.selected();if(selected!=null)open(selected.path());}
    void merge(String source){
        var snapshot=host.repository();if(snapshot==null||!host.writeAvailable())return;
        form=new GitDialogs.State(GitDialogs.Mode.MERGE,snapshot.location());form.name.set(source);form.branch=snapshot.head().label();ui.gitDialog=form;host.modal(true);loadForm();
    }
    private void loadForm(){var owner=form;if(owner==null)return;owner.loading=true;owner.mergePlan=null;owner.error="";
        read(owner.location,token->state(owner.location,token),state->{if(form!=owner)return;observe(state);owner.mergeState=state;owner.loading=false;owner.branch=state.snapshot().head().label();owner.focusRequested=true;});
    }
    void action(GitDialogs.Action action){
        var owner=form;if(owner==null||ui.gitDialog!=owner)return;
        if(action==GitDialogs.Action.STOP){host.stop(owner.operationId);return;}if(action==GitDialogs.Action.DETAILS){host.details(owner.operationId);return;}
        if(action==GitDialogs.Action.CANCEL){cancel();return;}if(action==GitDialogs.Action.REFRESH){loadForm();return;}
        if(action!=GitDialogs.Action.APPLY||owner.loading||owner.busy)return;
        if(owner.mergePlan==null||!owner.mergePlan.sourceRef().equals(owner.name.text())){
            owner.loading=true;owner.error="";String source=owner.name.text();
            read(owner.location,token->{var state=state(owner.location,token);var result=service.prepareMerge(state,source,()->closed||nonce!=token);if(result instanceof PlanReady ready)return ready.plan();throw new IOException(result instanceof Failure failure?failure.message():"Merge is unavailable");},plan->{if(form==owner){owner.mergeState=plan.before();owner.mergePlan=plan;owner.loading=false;owner.focusRequested=true;}});
        }else if(host.dirty(owner.mergePlan)){var plan=owner.mergePlan;form=null;ui.gitDialog=null;host.modal(false);host.confirm(plan);}
        else host.write(owner.mergePlan);
    }
    void control(Action action){
        var snapshot=host.repository();if(snapshot==null||!host.writeAvailable())return;var location=snapshot.location();Object intent=host.intent();
        read(location,token->{var state=state(location,token);if(action==Action.CONTINUE&&state.kind()==Kind.MERGE){if(!state.canContinue())throw new IOException("Resolve and stage every conflict before Commit");return state;}
            var result=service.prepareMergeControl(state,action,()->closed||nonce!=token);if(result instanceof PlanReady ready)return ready.plan();throw new IOException(result instanceof Failure failure?failure.message():"Action is unavailable");},result->{if(!host.sameIntent(intent))return;if(result instanceof State state){observe(state);host.commit();}else host.confirm((Plan)result);});
    }
    void resolve(Choice choice){resolve(host.selected(),choice);}
    private void resolve(Conflict selected,Choice choice){
        if(selected==null||!host.writeAvailable())return;String fingerprint=host.savedFingerprint(selected);
        if(choice==Choice.SAVED&&fingerprint==null){host.warning("Save Result first (Ctrl+S), then Mark resolved");return;}
        var location=selected.state().snapshot().location();Object intent=host.intent();
        read(location,token->{var state=state(location,token);if(!state.version().equals(selected.state().version()))throw new IOException("Conflict stages changed; Refresh conflict before resolving");
            var read=service.mergeConflict(state,selected.path(),()->closed||nonce!=token);if(!(read instanceof ConflictReady ready))throw new IOException(read instanceof Failure failure?failure.message():"Conflict is unavailable");var conflict=ready.conflict();
            String expected=fingerprint==null?selected.diskVersion():fingerprint;
            if(!conflict.diskVersion().equals(expected))throw new IOException("Saved file differs from the captured Source; Update from disk or Save, then Refresh conflict");
            var result=service.prepareResolution(conflict,choice,()->closed||nonce!=token);if(result instanceof PlanReady plan)return plan.plan();throw new IOException(result instanceof Failure failure?failure.message():"Cannot prepare file decision");
        },plan->{if(host.sameIntent(intent))host.confirm(plan);});
    }
    void resume(Plan plan){
        if(plan.action()==Action.START){merge(plan.sourceRef());return;}
        if(plan.action()==Action.RESOLVE){resolve(plan.conflict(),plan.choice());return;}control(plan.action());
    }
    void started(String id){if(form!=null){form.busy=true;form.operationId=id;form.details=true;form.canStop=ui.gitOperation.canStop();}}
    void finished(RepositoryWrite.Result result){if(form!=null){boolean visible=ui.gitDialog==form;form.busy=false;form.loading=false;form.mergePlan=null;if(result.succeeded()||!visible){form=null;if(visible){ui.gitDialog=null;host.modal(false);}}else form.error=result.message();}refresh();}
    void cancel(){if(form!=null&&form.busy)return;++nonce;reads.cancelRead();form=null;ui.gitDialog=null;host.modal(false);}
    @Override public void close(){closed=true;++nonce;reads.close(0);}
}
