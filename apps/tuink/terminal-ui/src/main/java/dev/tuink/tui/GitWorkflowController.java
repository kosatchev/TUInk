package dev.tuink.tui;

import dev.tuink.workbench.concurrent.DocumentIoController;
import dev.tuiframe.text.UiSymbols;
import dev.tuink.project.git.*;
import java.util.*;
import java.util.function.*;

/** Window-owned drafts and bounded asynchronous preparation; all writes share the operation owner. */
final class GitWorkflowController implements AutoCloseable {
    interface Host extends GitReadController.Host {
        RepositorySnapshot repository();
        boolean current(RepositorySnapshot.Location location);
        boolean dirty(RepositoryStage.Request request);
        default boolean dirty(RepositoryWrite.Request request){return false;}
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
        default void commitDetails(RepositoryInspect.Details details) {}
        default void commitDetails(RepositoryInspect.Details details,List<String> prefix){commitDetails(details);}
        default void revision(RepositoryInspect.Version version) {}
        default BooleanSupplier inspectionContext(){return ()->true;}
        default void trees(RepositoryInspect.Trees trees) {}
        default void saveForWrite(RepositoryWrite.Request request, boolean copy) { warning("Save unsaved text before restoring"); }
    }
    private final Host host;
    private final RepositoryService service;
    private final dev.tuink.workbench.git.GitPreparation preparation;
    private final UiSessionState ui;
    private final GitReadController reads;
    private final LongSupplier clock;
    private record Draft(RepositorySnapshot.Location location,RepositoryCommit.Mode mode,String target) {}
    private final Map<Draft,GitDialogs.State> drafts=new HashMap<>();
    private static Draft draft(RepositorySnapshot.Location location,RepositoryCommit.Mode mode,String target){return new Draft(location,mode==RepositoryCommit.Mode.AMEND_STAGED?RepositoryCommit.Mode.AMEND_MESSAGE:mode,mode==RepositoryCommit.Mode.NORMAL?"":target);}
    private long nextCheck;
    GitWorkflowController(RepositoryService service,UiSessionState ui,Host host){this(service,ui,host,new DocumentIoController(),System::nanoTime);}
    GitWorkflowController(RepositoryService service,UiSessionState ui,Host host,DocumentIoController reads,LongSupplier clock){
        this.service=service;this.preparation=new dev.tuink.workbench.git.GitPreparation(service);this.ui=ui;this.host=host;this.reads=new GitReadController(ui,host,reads);this.clock=clock;
    }
    void tick(){
        reads.collect();var state=ui.gitDialog;if((GitNetworkWorkflow.networkState(state)||GitMergeWorkflow.form(state)||GitStashWorkflow.form(state)||GitRewriteWorkflow.form(state)||GitRecoveryWorkflow.form(state)))return;
        if(state!=null&&!host.current(state.location)){cancel();return;}
        if(state!=null&&state.mode==GitDialogs.Mode.COMMIT&&!state.busy&&!state.loading&&!reads.busy()&&clock.getAsLong()>=nextCheck){
            nextCheck=clock.getAsLong()+1_000_000_000L;load(state,false);
        }
        if(state!=null&&state.busy){
            var operation=ui.gitOperation;boolean before=state.canStop;state.canStop=operation.canStop();
            if(before!=state.canStop)host.invalidate();
        }
    }
    void commit(){commit(RepositoryCommit.Mode.NORMAL,null);}
    void commit(RepositoryCommit.Mode mode,RepositoryRefs.Target target){
        if(!host.writeAvailable())return;var snapshot=host.repository();if(snapshot==null){host.warning("No Git repository in this directory");return;}
        if(mode!=RepositoryCommit.Mode.NORMAL&&snapshot.head().objectId().isEmpty()){host.warning("Create a first commit before Amend or Fixup");return;}
        String oid=mode==RepositoryCommit.Mode.FIXUP&&target!=null?target.commitId():snapshot.head().objectId();
        var state=drafts.computeIfAbsent(draft(snapshot.location(),mode,oid),key->new GitDialogs.State(GitDialogs.Mode.COMMIT,snapshot.location()));
        state.commit().mode=mode;state.commit().target=target;
        if(mode==RepositoryCommit.Mode.AMEND_MESSAGE||mode==RepositoryCommit.Mode.AMEND_STAGED) {
            if(state.refPicker==null)state.refPicker=new dev.tuiframe.widget.DropDown<>(List.of(new dev.tuiframe.widget.DropDown.Option<>("Message only","Message only"),
                new dev.tuiframe.widget.DropDown.Option<>("Message and staged changes","Message and staged changes")),"Message only");
        }
        state.branch=snapshot.head().label();state.busy=false;state.stale=false;state.error="";open(state);load(state,true);
    }
    void details(RepositoryRefs.Target target){details(target,List.of());}
    void details(RepositoryRefs.Target target,List<String> prefix){
        var current=host.inspectionContext();var token=reads.begin();reads.submit(token, target.location(), ()->{return service.details(target,token);},result->{
            if(!current.getAsBoolean())return;
            if(result.succeeded()&&result.value() instanceof RepositoryInspect.DetailsReady ready)host.commitDetails(ready.details(),prefix);
            else host.warning(result.succeeded()&&result.value() instanceof RepositoryInspect.Failure failed?failed.message():"Commit details unavailable");
        });host.invalidate();
    }
    void revision(RepositoryInspect.VersionRequest request){
        var current=host.inspectionContext();var token=reads.begin();reads.submit(token, request.target().location(), ()->{return service.inspectVersion(request,token);},result->{
            if(!current.getAsBoolean())return;
            if(result.succeeded()&&result.value() instanceof RepositoryInspect.VersionReady ready)host.revision(ready.version());
            else host.warning(result.succeeded()&&result.value() instanceof RepositoryInspect.Failure failed?failed.message():"Previous revision unavailable");
        });host.invalidate();
    }
    void compare(RepositoryRefs.Target before,RepositoryRefs.Target after){
        var snapshot=host.repository();if(snapshot==null){host.warning("No Git repository");return;}
        var state=new GitDialogs.State(GitDialogs.Mode.COMPARE,snapshot.location());state.branch=snapshot.head().label();state.comparison().context=new RepositoryBranches.Request(snapshot.location(),snapshot.head());
        state.comparison().before=before;state.comparison().after=after;
        state.comparison().beforeRef.set(before==null?snapshot.head().objectId():before.commitId());state.comparison().afterRef.set(after==null?snapshot.head().objectId():after.commitId());open(state);
    }
    void filters(RepositoryHistory.Filters initial,Consumer<RepositoryHistory.Filters> accept){
        var snapshot=host.repository();if(snapshot==null){host.warning("Git filters need a repository");return;}
        var state=new GitDialogs.State(GitDialogs.Mode.FILTERS,snapshot.location());state.branch=snapshot.head().label();state.filtersDraft().text.set(initial.text());state.filtersDraft().author.set(initial.author());
        state.filtersDraft().since.set(initial.since());state.filtersDraft().until.set(initial.until());state.filtersDraft().path.set(initial.path());state.filtersDraft().accept=accept;open(state);
    }
    private void compare(GitDialogs.State state){
        state.loading=true;state.error="";var token=reads.begin();
        var before=state.comparison().before!=null&&state.comparison().beforeRef.text().equals(state.comparison().before.commitId())?state.comparison().before:null;
        var after=state.comparison().after!=null&&state.comparison().afterRef.text().equals(state.comparison().after.commitId())?state.comparison().after:null;
        var request=new RepositoryInspect.Compare(state.comparison().context,state.comparison().beforeRef.text().strip(),state.comparison().afterRef.text().strip(),before,after);
        reads.submit(token, state.location, ()->{return service.compareTrees(request,token);},result->{
            if(ui.gitDialog!=state)return;state.loading=false;
            if(result.succeeded()&&result.value() instanceof RepositoryInspect.TreesReady ready){cancel();host.trees(ready.trees());}
            else state.error=result.succeeded()&&result.value() instanceof RepositoryInspect.Failure failed?failed.message():"Cannot compare these trees";
            host.invalidate();
        });host.invalidate();
    }
    void identity(){
        if(!host.writeAvailable())return;var snapshot=host.repository();if(snapshot==null){host.warning("No Git repository in this directory");return;}
        var state=new GitDialogs.State(GitDialogs.Mode.IDENTITY,snapshot.location());state.branch=snapshot.head().label();open(state);load(state,true);
    }
    void refs(RepositoryRefs.Action action,RepositoryRefs.Target target) {
        if(!host.writeAvailable()||!host.current(target.location()))return;
        var state=new GitDialogs.State(GitDialogs.Mode.REFS,target.location());state.refs().action=action;state.branch=target.head().label();
        state.loading=true;open(state);var token=reads.begin();
        reads.submit(token, target.location(), ()->{
            var preview=service.refPreview(target,token);
            var catalog=action==RepositoryRefs.Action.UPSTREAM?service.branches(new RepositoryBranches.Request(target.location(),target.head()),token):null;
            return new RefRead(preview,catalog);
        },result->{
            if(ui.gitDialog!=state)return;state.loading=false;
            if(result.succeeded()&&result.value().preview() instanceof RepositoryRefs.Ready ready) {
                state.refs().preview=ready.preview();
                if(action==RepositoryRefs.Action.RENAME)state.field(GitDialogs.Target.NAME).set(target.name());
                if(action==RepositoryRefs.Action.TRACK)state.field(GitDialogs.Target.NAME).set(target.name().substring(target.name().indexOf('/')+1));
                if(action==RepositoryRefs.Action.CREATE_TAG)state.refPicker=new dev.tuiframe.widget.DropDown<>(List.of(
                    new dev.tuiframe.widget.DropDown.Option<>("Lightweight","Lightweight"),new dev.tuiframe.widget.DropDown.Option<>("Annotated","Annotated")),"Lightweight");
                if(action==RepositoryRefs.Action.UPSTREAM) {
                    if(result.value().catalog() instanceof RepositoryBranches.CatalogReady catalog)state.refs().upstreams=catalog.catalog().refs().stream()
                        .filter(ref->ref.scope()==RepositoryBranches.Scope.REMOTE).map(ref->new RepositoryRefs.Target(target.location(),target.head(),ref.fullName(),ref.objectId(),ref.objectId())).toList();
                    if(!state.refs().upstreams.isEmpty())state.refPicker=new dev.tuiframe.widget.DropDown<>(state.refs().upstreams.stream().map(ref->new dev.tuiframe.widget.DropDown.Option<>(ref.ref(),ref.name())).toList(),state.refs().upstreams.getFirst().ref());
                }
                state.focusRequested=true;
            } else {state.stale=true;state.error=result.succeeded()&&result.value().preview() instanceof RepositoryRefs.Failure failed?failed.message():"Cannot read selected ref";}
            host.invalidate();
        });host.invalidate();
    }
    private record RefRead(RepositoryRefs.Result preview,RepositoryBranches.CatalogResult catalog) {}
    void tagDetails(RepositoryRefs.Target target) {
        var token=reads.begin();reads.submit(token, target.location(), ()->service.refPreview(target,token),result->{

            if(result.succeeded()&&result.value() instanceof RepositoryRefs.Ready ready)host.refDetails(ready.preview());
            else host.warning(result.succeeded()&&result.value() instanceof RepositoryRefs.Failure failed?failed.message():"Tag details unavailable");host.invalidate();
        });host.invalidate();
    }
    void continueSwitch(RepositoryRefs.Change request) {
        if(!host.current(request.location())||!host.writeAvailable())return;
        var dirty=host.dirtyPaths(request.location());
        var state=new GitDialogs.State(dirty.isEmpty()?GitDialogs.Mode.REFS:GitDialogs.Mode.REF_DIRTY,request.location());
        state.refs().pending=request;state.refs().preview=request.preview();state.refs().action=request.action();state.branch=request.head().label();state.dirtyPaths=dirty;open(state);
        state.field(GitDialogs.Target.NAME).set(request.name());state.refs().force=request.force();state.refs().switchAfter=request.switchAfter();
        if(dirty.isEmpty())host.write(request);
    }
    void batch(RepositoryStage.Action action){
        if(!host.writeAvailable())return;var snapshot=host.repository();if(snapshot==null){host.warning("No Git repository in this directory");return;}
        var token=reads.begin();
        reads.submit(token, snapshot.location(), ()->{return service.prepareBatch(snapshot.location().workTree(),action,token);},result->{

            if(result.succeeded()&&result.value() instanceof RepositoryStage.BatchPrepared prepared){
                var state=new GitDialogs.State(GitDialogs.Mode.BATCH,snapshot.location());state.batch().request=prepared.request();state.branch=snapshot.head().label();
                state.dirtyCount=host.dirtyCount(snapshot.location());open(state);
            }else host.warning(result.succeeded()&&result.value() instanceof RepositoryStage.Failure failure?failure.message():"Cannot prepare Git changes");
        });host.invalidate();
    }
    void prepareFile(RepositoryComparison.Request file,BooleanSupplier current){
        if(!host.writeAvailable())return;var token=reads.begin();
        var action=file.kind()==RepositoryComparison.Kind.STAGED?RepositoryStage.Action.UNSTAGE:RepositoryStage.Action.STAGE;
        reads.submit(token, file.location(), ()->{return service.prepareStage(file,action,token);},result->{
            if(!current.getAsBoolean())return;
            if(result.succeeded()&&result.value() instanceof RepositoryStage.Prepared ready)stage(ready.request(),false);
            else host.warning(result.succeeded()&&result.value() instanceof RepositoryStage.Failure failure?failure.message():"Cannot prepare selected file");
        });host.invalidate();
    }
    void stage(RepositoryStage.Request request,boolean explicitlySaved){
        if(!host.writeAvailable())return;
        if(!explicitlySaved&&request.action()==RepositoryStage.Action.STAGE&&host.dirty(request)){
            var state=new GitDialogs.State(GitDialogs.Mode.DIRTY,request.location());state.stage().request=request;state.branch=request.head().label();open(state);
        }else host.write(request);
    }
    void confirm(RepositoryWrite.Request request) {
        if (!host.writeAvailable() || !host.current(request.location())) {request.close();return;}
        RepositoryStage.Request file = request instanceof RepositoryPatch.Request patch ? patch.indexRequest()
            : request instanceof RepositoryRestore.Request restore ? new RepositoryStage.Request(restore.comparison(),restore.version()) : null;
        boolean restore = request instanceof RepositoryLocal.Request local&&local.changesFiles()||request instanceof RepositoryRecovery.Plan reset&&reset.changesFiles()||request instanceof RepositoryRewrite.Plan||request instanceof RepositoryStash.Plan stash&&stash.changesFiles()||request instanceof RepositoryMerge.Plan||request instanceof RepositoryNetwork.Plan plan&&plan.changesFiles()||request instanceof RepositoryRestore.Request || request instanceof RepositoryPatch.Request patch && patch.action()==RepositoryPatch.Action.RESTORE;
        boolean dirty = restore && (file!=null?host.dirty(file):host.dirty(request));
        var state=new GitDialogs.State(dirty?GitDialogs.Mode.WRITE_DIRTY:GitDialogs.Mode.WRITE,request.location());
        state.write().request=request;state.branch=request.head().label();
        var lines=new ArrayList<String>();
        lines.add((request instanceof RepositoryRewrite.Plan||request instanceof RepositoryRecovery.Plan?"Target: ":"File: ")+request.target());
        if(request instanceof RepositoryLocal.Request local){
            if(local instanceof RepositoryWorktrees.Plan plan)lines.addAll(plan.details());
            else if(local instanceof RepositoryPatchTransfer.Plan plan){lines.addAll(plan.details().stream().limit(100).toList());lines.add("Target: "+plan.spec().scope());}
            else if(local instanceof RepositoryBisect.Plan plan)lines.addAll(plan.details());
        } else if(request instanceof RepositoryPatch.Request patch) {
            lines.add("Source: "+UiSymbols.label(patch.snapshot().request().kind().label()));
            lines.add("Target: "+(restore?"Working file on disk":"Index only"));
            lines.add("Changed lines: "+patch.changes()+UiSymbols.label(" · ")+(patch.hunk()?"current hunk":"selected range"));
        } else if(request instanceof RepositoryRecovery.Plan plan){
            lines.add("HEAD: "+plan.head().objectId()+UiSymbols.label(" → ")+plan.targetId());
            lines.add("Index: "+(plan.spec().mode()==RepositoryRecovery.Mode.SOFT?"preserved":"selected commit tree"));
            lines.add("Working files: "+(plan.changesFiles()?UiSymbols.label("selected commit tree · unsaved documents use Save / Save copy / Cancel"):"preserved"));
            lines.add("Affected paths: "+plan.paths().size());for(var path:plan.paths().stream().limit(100).toList())lines.add(path.label());
        } else if(request instanceof RepositoryRewrite.Plan plan){
            lines.add("HEAD: "+plan.head().objectId());lines.add("Action: "+plan.label());
            if(plan.control()!=null){lines.addAll(plan.draft().before().details());lines.add("Original HEAD: "+plan.draft().before().originalHead());}
            else{lines.add("Upstream: "+plan.draft().upstreamId());lines.add("Onto: "+plan.draft().ontoId());for(var step:plan.steps())lines.add(step.label());}
            lines.add("Saved files/index can change; unsaved documents use Save / Save copy / Cancel.");
        } else if(request instanceof RepositoryMerge.Plan plan){
            lines.add("Operation: "+plan.before().label()+UiSymbols.label(" · HEAD @")+plan.head().objectId());
            lines.add("Action: "+plan.label()+UiSymbols.label(" · affected paths: ")+plan.paths().size());
            lines.addAll(plan.before().details());
            if(!plan.before().message().isEmpty()){lines.add("Recorded message:");lines.addAll(plan.before().message().lines().limit(100).toList());}
            if(plan.action()==RepositoryMerge.Action.ABORT||plan.action()==RepositoryMerge.Action.SKIP)lines.add("Saved operation results can be replaced; unsaved documents use Save/Save copy/Cancel.");
            if(plan.conflict()!=null){lines.add("Path: "+plan.conflict().path().label());lines.add("Index stages: "+plan.conflict().base().objectId()+" / "+plan.conflict().current().objectId()+" / "+plan.conflict().incoming().objectId());lines.add("Saved bytes SHA256: "+plan.conflict().diskVersion());lines.add(plan.choice()==RepositoryMerge.Choice.DELETE?"Delete this working path and its index entries":plan.choice()==RepositoryMerge.Choice.SAVED?"Stage only the saved Result; Buffer stays separate":"Replace this working file from the selected index stage, then stage it");}
            for(var path:plan.paths().stream().limit(100).toList())lines.add(path.label());
        } else if(request instanceof RepositoryStash.Plan plan){
            lines.add("HEAD: "+plan.head().objectId());
            if(plan.selection().entry()!=null)lines.add("Stash: "+plan.selection().entry().selector()+" @"+plan.selection().entry().objectId());
            if(!plan.baseObject().isEmpty())lines.add("Base: "+plan.baseObject());
            lines.add("Affected paths: "+plan.paths().size());
            lines.add("Include untracked: "+plan.selection().includeUntracked()+UiSymbols.label(" · Keep index: ")+plan.selection().keepIndex()+UiSymbols.label(" · Restore index: ")+plan.selection().restoreIndex());
            if(!plan.selection().branch().isEmpty())lines.add("New branch: "+plan.selection().branch());
            if(!plan.selection().message().isEmpty())lines.add("Message: "+plan.selection().message());
            for(var path:plan.paths().stream().limit(100).toList())lines.add(path.label());
        } else if(request instanceof RepositoryNetwork.Plan plan){
            lines.add("Destination: "+plan.destination());for(var update:plan.updates()){lines.add(update.source()+UiSymbols.label(" → ")+update.destination());lines.add(update.before()+UiSymbols.label(" → ")+update.after());}
            lines.add("Affected files: "+plan.paths().size());
        } else if(request instanceof RepositoryRestore.Request selected) {
            lines.add("Source: "+(selected.source()==RepositoryRestore.Source.COMMIT?UiSymbols.label("selected version · blob"):selected.source())+" @"+selected.objectId().substring(0,Math.min(12,selected.objectId().length())));
            lines.add(UiSymbols.label("Target: Working file on disk · whole file"));
        }
        lines.add(request instanceof RepositoryStash.Plan stash?(stash.changesFiles()?"Saved files and index can change; unsaved text uses Save / Save copy / Cancel":"Only the selected stash entry is removed"):request instanceof RepositoryRecovery.Plan reset&&reset.changesFiles()||request instanceof RepositoryMerge.Plan||request instanceof RepositoryRewrite.Plan||request instanceof RepositoryNetwork.Plan network&&network.changesFiles()?"Git updates the index and working files only after confirmation":restore?UiSymbols.label("Index preserved · unsaved text must be resolved"):"Working file and editor text preserved");
        state.write().confirmation=List.copyOf(lines);
        state.loading=request instanceof RepositoryPatch.Request&&!dirty;open(state);
        if(state.loading&&request instanceof RepositoryPatch.Request patch) {
            var token=reads.begin();
            reads.submit(token, state.location, ()->{return service.validatePatch(patch,token);},result->{
                if(ui.gitDialog!=state)return;
                state.loading=false;
                if(!result.succeeded()||!result.value().applicable()) {
                    state.stale=true;state.error=result.succeeded()?result.value().problem():"Cannot validate patch inputs; refresh Diff";
                }
                host.invalidate();
            });host.invalidate();
        }
    }
    void restore(RepositoryComparison.Request file,RepositoryRestore.Source source,String oid,String mode,BooleanSupplier current) {
        if(!host.writeAvailable())return;var token=reads.begin();
        reads.submit(token, file.location(), ()->{return service.prepareRestore(file,source,oid,mode,token);},result->{
            if(!current.getAsBoolean())return;
            if(result.succeeded()&&result.value() instanceof RepositoryRestore.Ready ready)confirm(ready.request());
            else host.warning(result.succeeded()&&result.value() instanceof RepositoryRestore.Failure failure?failure.message():"Cannot prepare restoration");
        });host.invalidate();
    }
    void resumeWrite(RepositoryWrite.Request request) {
        if(request instanceof RepositoryRestore.Request restore)restore(restore.comparison(),restore.source(),restore.objectId(),restore.mode(),()->host.current(request.location()));
        else confirm(request);
    }
    void version(dev.tuink.workbench.history.FileVersion version,BooleanSupplier current,Consumer<dev.tuink.workbench.history.FileVersion.Content> accept) {
        var token=reads.begin();
        reads.submit(token, null, ()->{
            var content=version.content().read(token);version.content().validate(token);return content;
        },result->{
            if(!current.getAsBoolean()){host.warning("Document changed; choose the version again");return;}
            if(result.succeeded())accept.accept(result.value());
            else host.warning("Cannot use this version: "+(result.failure()==null?"reading cancelled":result.failure().getMessage()));
        });host.invalidate();
    }
    private void open(GitDialogs.State state){reads.cancel();ui.gitDialog=state;state.focusRequested=true;host.modal(true);nextCheck=clock.getAsLong()+1_000_000_000L;host.invalidate();}
    void cancel(){
        if(ui.gitDialog!=null&&ui.gitDialog.busy)return;
        if(ui.gitDialog!=null&&ui.gitDialog.writeRequest()!=null)ui.gitDialog.writeRequest().close();
        if(ui.gitDialog!=null&&ui.gitDialog.mode==GitDialogs.Mode.COMMIT)ui.gitDialog.commit().preview=null;
        reads.cancel();ui.gitDialog=null;host.modal(false);host.invalidate();
    }
    private void load(GitDialogs.State state,boolean explicit){
        var token=reads.begin();if(explicit){state.loading=true;state.focusRequested=true;}
        var scope=state.scopes.value();
        var location=state.location; boolean commit=state.mode==GitDialogs.Mode.COMMIT;
        var mode=commit?state.commit().mode:null;var target=commit?state.commit().target:null;
        reads.submit(token, location, ()->{return commit?preparation.commit(location,mode,target,token):service.identity(location.workTree(),scope,token);},result->{
            if(ui.gitDialog!=state)return;state.loading=false;
            if(result.succeeded()&&result.value() instanceof dev.tuink.workbench.git.GitPreparation.CommitReady ready){
                if(!explicit&&state.commit().preview!=null&&!state.commit().preview.version().equals(ready.preview().version()))state.stale=true;
                else if(explicit){state.commit().preview=ready.preview();state.stale=false;state.error=ready.problem();state.branch=state.commit().preview.snapshot().head().label();
                    if(ready.details()!=null){state.commit().details=ready.details();state.commit().target=ready.details().target();
                        if(state.field(GitDialogs.Target.SUMMARY).text().isBlank()&&!state.commit().seeded.equals(state.commit().target.commitId())) {
                            String message=ready.details().message();
                            if(message.getBytes(java.nio.charset.StandardCharsets.UTF_8).length>65536){state.stale=true;state.error=UiSymbols.label("Original message exceeds the 64 KiB edit limit · use Details");}
                            else {int end=message.indexOf('\n');String summary=end<0?message:message.substring(0,end);String body=end<0?"":message.substring(end+1).replaceFirst("^\n","");
                                state.field(GitDialogs.Target.SUMMARY).set((state.commit().mode==RepositoryCommit.Mode.FIXUP?"fixup! ":"")+summary);state.description().set(state.commit().mode==RepositoryCommit.Mode.FIXUP?"":body);state.commit().seeded=state.commit().target.commitId();}
                        }
                    }else if(state.commit().mode!=RepositoryCommit.Mode.NORMAL)state.stale=true;
                    else if(!state.commit().preview.mergeHeads().isEmpty()&&state.field(GitDialogs.Target.SUMMARY).text().isBlank()){
                        String message=state.commit().preview.initialMessage();int end=message.indexOf('\n');state.field(GitDialogs.Target.SUMMARY).set(end<0?message:message.substring(0,end));state.description().set(end<0?"":message.substring(end+1).replaceFirst("^\n",""));
                    }
                }
            }else if(result.succeeded()&&result.value() instanceof RepositoryIdentity.Ready ready){
                state.identity().snapshot=ready.snapshot();state.identity().authorName.set(state.identity().snapshot.name());state.identity().authorEmail.set(state.identity().snapshot.email());state.error="";
            }else {
                if(state.mode==GitDialogs.Mode.COMMIT)state.stale=true;
                state.error=result.succeeded()&&result.value() instanceof dev.tuink.workbench.git.GitPreparation.CommitFailed failure&&!failure.message().isEmpty()?failure.message()
                    :result.succeeded()&&result.value() instanceof RepositoryIdentity.Failure failure?failure.message():UiSymbols.label("Cannot read Git inputs · Refresh");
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
                var file=state.selectedFile();if(file!=null&&state.commit().preview!=null&&!state.stale){
                    var request=new RepositoryComparison.Request(state.location,state.commit().preview.snapshot().head(),file,RepositoryComparison.Kind.STAGED);
                    cancel();host.diff(request);
                }
            }
            case SAVE_AND_STAGE->{var request=state.stage().request;cancel();host.saveAndStage(request);}
            case STAGE_SAVED->{var request=state.stage().request;cancel();host.write(request);}
            case SAVE_REF,COPY_REF->{var request=state.writeRequest();state.writeRequest(null);var ref=state.mode==GitDialogs.Mode.REF_DIRTY?state.refs().pending:null;cancel();if(request!=null)host.saveForWrite(request,action==GitDialogs.Action.COPY_REF);else host.saveForSwitch(ref,action==GitDialogs.Action.COPY_REF);}
            case APPLY->{
                if(state.busy||state.loading||!host.writeAvailable())return;
                state.error=state.validation();if(!state.error.isEmpty())return;
                if(state.mode==GitDialogs.Mode.FILTERS){var value=state.filters();var accept=state.filtersDraft().accept;cancel();accept.accept(value);}
                else if(state.mode==GitDialogs.Mode.COMPARE){compare(state);}
                else if(state.mode==GitDialogs.Mode.WRITE){host.write(state.write().request);}
                else if(state.mode==GitDialogs.Mode.BATCH){var request=state.batch().request;cancel();host.write(request);}
                else if(state.mode==GitDialogs.Mode.REFS) {
                    var upstream=state.refPicker==null?null:state.refs().upstreams.stream().filter(ref->ref.ref().equals(state.refPicker.value())).findFirst().orElse(null);
                    var request=new RepositoryRefs.Change(state.refs().preview,state.refs().action,state.field(GitDialogs.Target.NAME).text(),upstream,
                        state.refPicker!=null&&state.refPicker.value().equals("Annotated"),state.description().text(),state.refs().force,state.refs().switchAfter,state.signingOptions());
                    if(request.changesFiles()) {cancel();continueSwitch(request);}else host.write(request);
                }else host.write(state.mode==GitDialogs.Mode.COMMIT?new RepositoryCommit.Request(state.commit().preview,state.message(),state.actualCommitMode(),state.commit().mode==RepositoryCommit.Mode.FIXUP?state.commit().target:null,state.signingOptions()):new RepositoryIdentity.Change(state.identity().snapshot,state.field(GitDialogs.Target.NAME).text(),state.field(GitDialogs.Target.EMAIL).text()));
            }
            default->{}
        }host.invalidate();
    }
    void started(String id){var state=ui.gitDialog;if(state!=null){state.busy=true;state.loading=false;state.details=true;state.operationId=id;reads.cancel();}}
    void finished(RepositoryWrite.Request request,RepositoryWrite.Result result){
        var draft=request instanceof RepositoryCommit.Request commit?drafts.get(draft(request.location(),commit.mode(),commit.mode()==RepositoryCommit.Mode.FIXUP?commit.fixupTarget().commitId():commit.head().objectId())):null;
        if(draft!=null&&result.succeeded()&&draft.message().equals(((RepositoryCommit.Request)request).message())){draft.field(GitDialogs.Target.SUMMARY).clear();draft.description().set("");}
        if(draft!=null&&ui.gitDialog!=draft)draft.commit().preview=null;
        var state=ui.gitDialog;if(state==null||!state.location.equals(request.location()))return;
        state.busy=false;state.canStop=false;state.error=result.message();
        if(result.succeeded()){
            cancel();
        }else if(state.mode==GitDialogs.Mode.COMMIT){state.stale=true;nextCheck=clock.getAsLong()+1_000_000_000L;}
        else if(state.mode==GitDialogs.Mode.IDENTITY)state.stale=true;
        else if(state.mode==GitDialogs.Mode.REFS||state.mode==GitDialogs.Mode.WRITE)state.stale=true;
        host.invalidate();
    }
    boolean ready(){return reads.ready();}
    @Override public void close(){reads.close();if(ui.gitDialog!=null&&!ui.gitDialog.busy&&ui.gitDialog.writeRequest()!=null)ui.gitDialog.writeRequest().close();drafts.clear();}
}
