package dev.tuink.tui;

import dev.tuink.project.git.*;
import java.util.*;
import java.util.function.*;

/** Window-owned drafts and bounded asynchronous preparation; all writes share the operation owner. */
final class GitWorkflowController implements AutoCloseable {
    interface Host {
        RepositorySnapshot repository();
        boolean current(RepositorySnapshot.Location location);
        boolean dirty(RepositoryStage.Request request);
        int dirtyCount(RepositorySnapshot.Location location);
        boolean writeAvailable();
        void write(RepositoryWrite.Request request);
        void saveAndStage(RepositoryStage.Request request);
        void diff(RepositoryComparison.Request request);
        void modal(boolean open);
        void details(String operation);
        void stop(String operation);
        void warning(String text);
        void invalidate();
        default List<String> dirtyPaths(RepositorySnapshot.Location location) { return List.of(); }
        default void saveForSwitch(RepositoryRefs.Change request,boolean copy) { warning("Save the unsaved documents first"); }
        default void refDetails(RepositoryRefs.Preview preview) {}
        default void saveForWrite(RepositoryWrite.Request request, boolean copy) { warning("Save unsaved text before restoring"); }
    }
    private final Host host;
    private final RepositoryService service;
    private final UiSessionState ui;
    private final DocumentIoController reads;
    private final LongSupplier clock;
    private final Map<RepositorySnapshot.Location,GitDialogs.State> drafts=new HashMap<>();
    private volatile long nonce;
    private long nextCheck;
    private volatile boolean closed;
    GitWorkflowController(RepositoryService service,UiSessionState ui,Host host){this(service,ui,host,new DocumentIoController(),System::nanoTime);}
    GitWorkflowController(RepositoryService service,UiSessionState ui,Host host,DocumentIoController reads,LongSupplier clock){
        this.service=service;this.ui=ui;this.host=host;this.reads=reads;this.clock=clock;
    }
    void tick(){
        reads.collect();var state=ui.gitDialog;
        if(state!=null&&!host.current(state.location)){cancel();return;}
        if(state!=null&&state.mode==GitDialogs.Mode.COMMIT&&!state.busy&&!state.loading&&!reads.busy()&&clock.getAsLong()>=nextCheck){
            nextCheck=clock.getAsLong()+1_000_000_000L;load(state,false);
        }
        if(state!=null&&state.busy){
            var operation=ui.gitOperation;boolean before=state.canStop;state.canStop=operation.canStop();
            if(before!=state.canStop)host.invalidate();
        }
    }
    void commit(){
        if(!host.writeAvailable())return;var snapshot=host.repository();if(snapshot==null){host.warning("No Git repository in this directory");return;}
        var state=drafts.computeIfAbsent(snapshot.location(),location->new GitDialogs.State(GitDialogs.Mode.COMMIT,location));
        state.branch=snapshot.head().label();state.busy=false;state.stale=false;state.error="";open(state);load(state,true);
    }
    void identity(){
        if(!host.writeAvailable())return;var snapshot=host.repository();if(snapshot==null){host.warning("No Git repository in this directory");return;}
        var state=new GitDialogs.State(GitDialogs.Mode.IDENTITY,snapshot.location());state.branch=snapshot.head().label();open(state);load(state,true);
    }
    void refs(RepositoryRefs.Action action,RepositoryRefs.Target target) {
        if(!host.writeAvailable()||!host.current(target.location()))return;
        var state=new GitDialogs.State(GitDialogs.Mode.REFS,target.location());state.refAction=action;state.branch=target.head().label();
        state.loading=true;open(state);long token=++nonce;
        reads.submit(()->{try {
            var preview=service.refPreview(target,()->closed||token!=nonce);
            var catalog=action==RepositoryRefs.Action.UPSTREAM?service.branches(new RepositoryBranches.Request(target.location(),target.head()),()->closed||token!=nonce):null;
            return new RefRead(preview,catalog);
        }finally{host.invalidate();}},result->{
            if(token!=nonce||ui.gitDialog!=state||!host.current(target.location()))return;state.loading=false;
            if(result.succeeded()&&result.value().preview() instanceof RepositoryRefs.Ready ready) {
                state.ref=ready.preview();
                if(action==RepositoryRefs.Action.RENAME)state.name.set(target.name());
                if(action==RepositoryRefs.Action.TRACK)state.name.set(target.name().substring(target.name().indexOf('/')+1));
                if(action==RepositoryRefs.Action.CREATE_TAG)state.refPicker=new dev.tuiframe.widget.DropDown<>(List.of(
                    new dev.tuiframe.widget.DropDown.Option<>("Lightweight","Lightweight"),new dev.tuiframe.widget.DropDown.Option<>("Annotated","Annotated")),"Lightweight");
                if(action==RepositoryRefs.Action.UPSTREAM) {
                    if(result.value().catalog() instanceof RepositoryBranches.CatalogReady catalog)state.upstreams=catalog.catalog().refs().stream()
                        .filter(ref->ref.scope()==RepositoryBranches.Scope.REMOTE).map(ref->new RepositoryRefs.Target(target.location(),target.head(),ref.fullName(),ref.objectId(),ref.objectId())).toList();
                    if(!state.upstreams.isEmpty())state.refPicker=new dev.tuiframe.widget.DropDown<>(state.upstreams.stream().map(ref->new dev.tuiframe.widget.DropDown.Option<>(ref.ref(),ref.name())).toList(),state.upstreams.getFirst().ref());
                }
                state.focusRequested=true;
            } else {state.stale=true;state.error=result.succeeded()&&result.value().preview() instanceof RepositoryRefs.Failure failed?failed.message():"Cannot read selected ref";}
            host.invalidate();
        });host.invalidate();
    }
    private record RefRead(RepositoryRefs.Result preview,RepositoryBranches.CatalogResult catalog) {}
    void tagDetails(RepositoryRefs.Target target) {
        long token=++nonce;reads.cancelRead();reads.submit(()->service.refPreview(target,()->closed||token!=nonce),result->{
            if(token!=nonce||!host.current(target.location()))return;
            if(result.succeeded()&&result.value() instanceof RepositoryRefs.Ready ready)host.refDetails(ready.preview());
            else host.warning(result.succeeded()&&result.value() instanceof RepositoryRefs.Failure failed?failed.message():"Tag details unavailable");host.invalidate();
        });host.invalidate();
    }
    void continueSwitch(RepositoryRefs.Change request) {
        if(!host.current(request.location())||!host.writeAvailable())return;
        var dirty=host.dirtyPaths(request.location());
        var state=new GitDialogs.State(dirty.isEmpty()?GitDialogs.Mode.REFS:GitDialogs.Mode.REF_DIRTY,request.location());
        state.pendingRef=request;state.ref=request.preview();state.refAction=request.action();state.branch=request.head().label();state.dirtyPaths=dirty;open(state);
        state.name.set(request.name());state.force=request.force();state.switchAfter=request.switchAfter();
        if(dirty.isEmpty())host.write(request);
    }
    void batch(RepositoryStage.Action action){
        if(!host.writeAvailable())return;var snapshot=host.repository();if(snapshot==null){host.warning("No Git repository in this directory");return;}
        long token=++nonce;reads.cancelRead();
        reads.submit(()->{try{return service.prepareBatch(snapshot.location().workTree(),action,()->closed||token!=nonce);}finally{host.invalidate();}},result->{
            if(token!=nonce||!host.current(snapshot.location()))return;
            if(result.succeeded()&&result.value() instanceof RepositoryStage.BatchPrepared prepared){
                var state=new GitDialogs.State(GitDialogs.Mode.BATCH,snapshot.location());state.batch=prepared.request();state.branch=snapshot.head().label();
                state.dirtyCount=host.dirtyCount(snapshot.location());open(state);
            }else host.warning(result.succeeded()&&result.value() instanceof RepositoryStage.Failure failure?failure.message():"Cannot prepare Git changes");
        });host.invalidate();
    }
    void prepareFile(RepositoryComparison.Request file,BooleanSupplier current){
        if(!host.writeAvailable())return;long token=++nonce;reads.cancelRead();
        var action=file.kind()==RepositoryComparison.Kind.STAGED?RepositoryStage.Action.UNSTAGE:RepositoryStage.Action.STAGE;
        reads.submit(()->{try{return service.prepareStage(file,action,()->closed||token!=nonce);}finally{host.invalidate();}},result->{
            if(token!=nonce||!current.getAsBoolean()||!host.current(file.location()))return;
            if(result.succeeded()&&result.value() instanceof RepositoryStage.Prepared ready)stage(ready.request(),false);
            else host.warning(result.succeeded()&&result.value() instanceof RepositoryStage.Failure failure?failure.message():"Cannot prepare selected file");
        });host.invalidate();
    }
    void stage(RepositoryStage.Request request,boolean explicitlySaved){
        if(!host.writeAvailable())return;
        if(!explicitlySaved&&request.action()==RepositoryStage.Action.STAGE&&host.dirty(request)){
            var state=new GitDialogs.State(GitDialogs.Mode.DIRTY,request.location());state.stage=request;state.branch=request.head().label();open(state);
        }else host.write(request);
    }
    void confirm(RepositoryWrite.Request request) {
        if (!host.writeAvailable() || !host.current(request.location())) return;
        RepositoryStage.Request file = request instanceof RepositoryPatch.Request patch ? patch.indexRequest()
            : request instanceof RepositoryRestore.Request restore ? new RepositoryStage.Request(restore.comparison(),restore.version()) : null;
        boolean restore = request instanceof RepositoryRestore.Request || request instanceof RepositoryPatch.Request patch && patch.action()==RepositoryPatch.Action.RESTORE;
        boolean dirty = restore && file!=null && host.dirty(file);
        var state=new GitDialogs.State(dirty?GitDialogs.Mode.WRITE_DIRTY:GitDialogs.Mode.WRITE,request.location());
        state.pendingWrite=request;state.branch=request.head().label();
        var lines=new ArrayList<String>();
        lines.add("File: "+request.target());
        if(request instanceof RepositoryPatch.Request patch) {
            lines.add("Source: "+patch.snapshot().request().kind().label());
            lines.add("Target: "+(restore?"Working file on disk":"Index only"));
            lines.add("Changed lines: "+patch.changes()+" · "+(patch.hunk()?"current hunk":"selected range"));
        } else if(request instanceof RepositoryRestore.Request selected) {
            lines.add("Source: "+(selected.source()==RepositoryRestore.Source.COMMIT?"selected version · blob":selected.source())+" @"+selected.objectId().substring(0,Math.min(12,selected.objectId().length())));
            lines.add("Target: Working file on disk · whole file");
        }
        lines.add(restore?"Index preserved · unsaved text must be resolved":"Working file and editor text preserved");
        state.confirmation=List.copyOf(lines);
        state.loading=request instanceof RepositoryPatch.Request&&!dirty;open(state);
        if(state.loading&&request instanceof RepositoryPatch.Request patch) {
            long token=nonce;
            reads.submit(()->{try{return service.validatePatch(patch,()->closed||token!=nonce);}finally{host.invalidate();}},result->{
                if(token!=nonce||ui.gitDialog!=state||!host.current(state.location))return;
                state.loading=false;
                if(!result.succeeded()||!result.value().applicable()) {
                    state.stale=true;state.error=result.succeeded()?result.value().problem():"Cannot validate patch inputs; refresh Diff";
                }
                host.invalidate();
            });host.invalidate();
        }
    }
    void restore(RepositoryComparison.Request file,RepositoryRestore.Source source,String oid,String mode,BooleanSupplier current) {
        if(!host.writeAvailable())return;long token=++nonce;reads.cancelRead();
        reads.submit(()->{try{return service.prepareRestore(file,source,oid,mode,()->closed||token!=nonce);}finally{host.invalidate();}},result->{
            if(token!=nonce||!current.getAsBoolean()||!host.current(file.location()))return;
            if(result.succeeded()&&result.value() instanceof RepositoryRestore.Ready ready)confirm(ready.request());
            else host.warning(result.succeeded()&&result.value() instanceof RepositoryRestore.Failure failure?failure.message():"Cannot prepare restoration");
        });host.invalidate();
    }
    void resumeWrite(RepositoryWrite.Request request) {
        if(request instanceof RepositoryRestore.Request restore)restore(restore.comparison(),restore.source(),restore.objectId(),restore.mode(),()->host.current(request.location()));
        else confirm(request);
    }
    void version(dev.tuink.workbench.history.FileVersion version,BooleanSupplier current,Consumer<dev.tuink.workbench.history.FileVersion.Content> accept) {
        long token=++nonce;reads.cancelRead();
        reads.submit(()->{try {
            var content=version.content().read(()->closed||token!=nonce);version.content().validate(()->closed||token!=nonce);return content;
        }finally{host.invalidate();}},result->{
            if(token!=nonce)return;
            if(!current.getAsBoolean()){host.warning("Document changed; choose the version again");return;}
            if(result.succeeded())accept.accept(result.value());
            else host.warning("Cannot use this version: "+(result.failure()==null?"reading cancelled":result.failure().getMessage()));
        });host.invalidate();
    }
    private void open(GitDialogs.State state){++nonce;reads.cancelRead();ui.gitDialog=state;state.focusRequested=true;host.modal(true);nextCheck=clock.getAsLong()+1_000_000_000L;host.invalidate();}
    void cancel(){
        if(ui.gitDialog!=null&&ui.gitDialog.busy)return;
        if(ui.gitDialog!=null)ui.gitDialog.preview=null;
        ++nonce;reads.cancelRead();ui.gitDialog=null;host.modal(false);host.invalidate();
    }
    private void load(GitDialogs.State state,boolean explicit){
        long token=++nonce;reads.cancelRead();if(explicit){state.loading=true;state.focusRequested=true;}
        var scope=state.scopes.value();
        reads.submit(()->{try{return state.mode==GitDialogs.Mode.COMMIT?service.prepareCommit(state.location.workTree(),()->closed||token!=nonce)
            :service.identity(state.location.workTree(),scope,()->closed||token!=nonce);}finally{host.invalidate();}},result->{
            if(token!=nonce||ui.gitDialog!=state||!host.current(state.location))return;state.loading=false;
            if(result.succeeded()&&result.value() instanceof RepositoryCommit.Ready ready){
                if(!explicit&&state.preview!=null&&!state.preview.version().equals(ready.preview().version()))state.stale=true;
                else if(explicit){state.preview=ready.preview();state.stale=false;state.error="";state.branch=state.preview.snapshot().head().label();}
            }else if(result.succeeded()&&result.value() instanceof RepositoryIdentity.Ready ready){
                state.identity=ready.snapshot();state.name.set(state.identity.name());state.email.set(state.identity.email());state.error="";
            }else {
                if(state.mode==GitDialogs.Mode.COMMIT)state.stale=true;
                state.error=result.succeeded()&&result.value() instanceof RepositoryCommit.Failure failure?failure.message()
                    :result.succeeded()&&result.value() instanceof RepositoryIdentity.Failure failure?failure.message():"Cannot read Git inputs · Refresh";
            }
            host.invalidate();
        });host.invalidate();
    }
    void action(GitDialogs.Action action){
        var state=ui.gitDialog;if(state==null||!host.current(state.location))return;
        switch(action){
            case CANCEL->cancel();
            case REFRESH,SCOPE->{if(!state.busy)load(state,true);}
            case DETAILS->host.details(state.operationId);
            case STOP->host.stop(state.operationId);
            case OPEN_FILE->{
                var file=state.selectedFile();if(file!=null&&state.preview!=null&&!state.stale){
                    var request=new RepositoryComparison.Request(state.location,state.preview.snapshot().head(),file,RepositoryComparison.Kind.STAGED);
                    cancel();host.diff(request);
                }
            }
            case SAVE_AND_STAGE->{var request=state.stage;cancel();host.saveAndStage(request);}
            case STAGE_SAVED->{var request=state.stage;cancel();host.write(request);}
            case SAVE_REF,COPY_REF->{var request=state.pendingWrite;var ref=state.pendingRef;cancel();if(request!=null)host.saveForWrite(request,action==GitDialogs.Action.COPY_REF);else host.saveForSwitch(ref,action==GitDialogs.Action.COPY_REF);}
            case APPLY->{
                if(state.busy||state.loading||!host.writeAvailable())return;
                state.error=state.validation();if(!state.error.isEmpty())return;
                if(state.mode==GitDialogs.Mode.WRITE){host.write(state.pendingWrite);}
                else if(state.mode==GitDialogs.Mode.BATCH){var request=state.batch;cancel();host.write(request);}
                else if(state.mode==GitDialogs.Mode.REFS) {
                    var upstream=state.refPicker==null?null:state.upstreams.stream().filter(ref->ref.ref().equals(state.refPicker.value())).findFirst().orElse(null);
                    var request=new RepositoryRefs.Change(state.ref,state.refAction,state.name.text(),upstream,
                        state.refPicker!=null&&state.refPicker.value().equals("Annotated"),state.description.text(),state.force,state.switchAfter);
                    if(request.changesFiles()) {cancel();continueSwitch(request);}else host.write(request);
                }else host.write(state.mode==GitDialogs.Mode.COMMIT?new RepositoryCommit.Request(state.preview,state.message()):new RepositoryIdentity.Change(state.identity,state.name.text(),state.email.text()));
            }
            default->{}
        }host.invalidate();
    }
    void started(String id){var state=ui.gitDialog;if(state!=null){state.busy=true;state.loading=false;state.details=true;state.operationId=id;++nonce;reads.cancelRead();}}
    void finished(RepositoryWrite.Request request,RepositoryWrite.Result result){
        var draft=request instanceof RepositoryCommit.Request commit?drafts.get(request.location()):null;
        if(draft!=null&&result.succeeded()&&draft.message().equals(((RepositoryCommit.Request)request).message())){draft.summary.clear();draft.description.set("");}
        if(draft!=null&&ui.gitDialog!=draft)draft.preview=null;
        var state=ui.gitDialog;if(state==null||!state.location.equals(request.location()))return;
        state.busy=false;state.canStop=false;state.error=result.message();
        if(result.succeeded()){
            cancel();
        }else if(state.mode==GitDialogs.Mode.COMMIT){state.stale=true;nextCheck=clock.getAsLong()+1_000_000_000L;}
        else if(state.mode==GitDialogs.Mode.IDENTITY)load(state,true);
        else if(state.mode==GitDialogs.Mode.REFS||state.mode==GitDialogs.Mode.WRITE)state.stale=true;
        host.invalidate();
    }
    boolean ready(){return reads.ready();}
    @Override public void close(){closed=true;++nonce;reads.close(0);drafts.clear();}
}
