package dev.tuink.tui;

import dev.tuink.workbench.concurrent.DocumentIoController;
import dev.tuiframe.text.UiSymbols;
import dev.tuink.project.git.*;
import dev.tuink.workbench.git.GitNetworkActions;
import dev.tuink.workbench.git.GitActionDecision;
import dev.tuink.project.git.RepositoryNetwork.*;
import dev.tuiframe.widget.*;
import java.nio.file.*;
import java.net.URI;
import java.util.*;
import java.util.function.*;

/** Network forms, authentication and creation share the existing Git modal and write-operation owner. */
final class GitNetworkWorkflow implements GitDialogWorkflow, AutoCloseable {
    interface Host extends GitReadController.Host {
        RepositorySnapshot repository();boolean current(RepositorySnapshot.Location location);boolean writeAvailable();
        void write(RepositoryWrite.Request request);void modal(boolean open);void invalidate();void warning(String message);
        void remotes(Catalog catalog);void resolveDirty(Plan plan);boolean dirty(Plan plan);void openFolder(Path folder);
        String directory();String selectedRemote();
    }
    private final RepositoryService service;
    private final GitNetworkActions actions;
    private final UiSessionState ui;
    private final Host host;
    private final GitReadController reads;
    private final DocumentIoController terminal=new DocumentIoController();
    private final dev.tuink.workbench.git.GitAuthenticationBroker broker;
    private GitDialogs.State form,auth,parent;
    private final dev.tuink.workbench.platform.ExternalTerminal externalTerminal;
    static boolean networkState(GitDialogs.State state){return state!=null&&switch(state.mode){case NETWORK,REMOTE,CREATE,AUTH->true;default->false;};}
    GitNetworkWorkflow(RepositoryService service,UiSessionState ui,Host host) {
        this(service,ui,host,new dev.tuink.workbench.jvm.platform.LinuxTerminalLauncher());
    }
    GitNetworkWorkflow(RepositoryService service,UiSessionState ui,Host host,dev.tuink.workbench.platform.ExternalTerminal externalTerminal) {
        this.service=service;this.actions=new GitNetworkActions(service);this.ui=ui;this.host=host;this.externalTerminal=Objects.requireNonNull(externalTerminal);
        this.broker=new dev.tuink.workbench.git.GitAuthenticationBroker(host::invalidate);this.reads=new GitReadController(ui,host);service.networkAuthentication(broker);
    }
    private RepositoryBranches.Request context(){var snapshot=host.repository();return snapshot==null?null:new RepositoryBranches.Request(snapshot.location(),snapshot.head());}
    void remotes(){
        var context=context();if(context==null){host.warning("No Git repository");return;}var token=reads.begin();
        reads.submit(token, context.location(), ()->{return service.remotes(context,token);},result->{

            if(result.succeeded()&&result.value() instanceof CatalogReady ready)host.remotes(ready.catalog());else host.warning(GitNetworkActions.failure(result.value(),result.failure()));
        });host.invalidate();
    }
    void remote(ConfigAction action){
        if(!host.writeAvailable())return;var context=context();if(context==null){host.warning("No Git repository");return;}
        var state=new GitDialogs.State(GitDialogs.Mode.REMOTE,context.location());state.remote().action=action;state.branch=context.head().label();String selected=host.selectedRemote();
        open(state);load(state,(catalog,inputs)->{
            try {
                var draft=actions.remote(catalog,action,selected);
                state.remote().remoteName.set(draft.name());state.remote().fetchUrl.set(draft.fetchUrl());state.remote().pushUrl.set(draft.pushUrl());state.error=UiSymbols.label(draft.warning());
            } catch(java.io.IOException invalid) {state.error=invalid.getMessage();}
        });
    }
    void operation(Action action){operation(action,null);}
    private void operation(Action action,Selection resumeSelection){
        if(!host.writeAvailable())return;var context=context();if(context==null){host.warning("No Git repository");return;}
        var state=new GitDialogs.State(GitDialogs.Mode.NETWORK,context.location());state.network().action=action;state.branch=context.head().label();
        var ref=ui.gitSelection.refTarget();String selected=host.selectedRemote();
        open(state);load(state,(catalog,inputs)->{
            var draft=actions.defaults(catalog,inputs.branches(),action,ref,selected);
            if(resumeSelection!=null){
                var previous=resumeSelection;
                try{draft=actions.resume(draft,previous);}catch(java.io.IOException invalid){state.error=invalid.getMessage();}
            }
            applyDefaults(state,draft);
        });
    }
    void creation(CreationKind kind){
        if(!host.writeAvailable())return;String directory=host.directory();if(directory==null)directory=Path.of(System.getProperty("user.dir")).toUri().toString();
        var location=new RepositorySnapshot.Location(directory,directory.endsWith("/")?directory+".git/":directory+"/.git/",directory.endsWith("/")?directory+".git/":directory+"/.git/");
        var state=new GitDialogs.State(GitDialogs.Mode.CREATE,location);state.creation().kind=kind;state.creation().directory.set(Path.of(URI.create(directory)).resolve(kind==CreationKind.CLONE?"repository":"new-repository").toString());state.creation().initialBranch.set(kind==CreationKind.INIT?"main":"");open(state);
    }
    private void open(GitDialogs.State state){reads.cancel();broker.clear();form=state;ui.gitDialog=state;host.modal(true);host.invalidate();}
    private void load(GitDialogs.State state,BiConsumer<Catalog,GitNetworkActions.Inputs> accept){
        state.loading=true;var token=reads.begin();
        reads.submit(token,state.location,()->actions.load(state.location,state.mode==GitDialogs.Mode.NETWORK,token),result->{
            if(form!=state)return;state.loading=false;
            if(result.succeeded()&&result.value().remotes() instanceof CatalogReady ready){
                state.networkCatalog(ready.catalog());state.branch=ready.catalog().context().head().label();accept.accept(ready.catalog(),result.value());state.focusRequested=true;
            }else state.error=GitNetworkActions.failure(result.succeeded()?result.value().remotes():null,result.failure());
            host.invalidate();
        });host.invalidate();
    }
    private static void applyDefaults(GitDialogs.State state,GitNetworkActions.Defaults draft){
        var names=draft.remotes().isEmpty()?List.of(""):draft.remotes();
        state.refPicker=new DropDown<>(names.stream().map(n->new DropDown.Option<>(n,n.isEmpty()?"No local remotes":n)).toList(),draft.remote());
        state.network().sourceRef.set(draft.source());state.network().destinationRef.set(draft.destination());state.network().tag.set(draft.tag());
        state.network().availableTags=draft.tags();state.network().tagsLimited=draft.tagsLimited();state.network().upstream=draft.setUpstream();
        state.sourcePicker=draft.sources().isEmpty()?null:new DropDown<>(draft.sources().stream().map(n->new DropDown.Option<>(n,n)).toList(),state.network().action==Action.PUSH_TAGS?draft.tag():draft.source());
    }
    private void prepare(GitDialogs.State state){
        state.loading=true;state.error="";state.network().plan=null;var token=reads.begin();var selection=state.networkSelection();
        reads.submit(token,state.location,()->actions.prepare(selection,broker,token),result->{
            if(form!=state){if(result.value()!=null)result.value().close();return;}state.loading=false;
            if(result.succeeded()&&result.value() instanceof GitNetworkActions.Review review){state.network().plan=review.plan();state.focusRequested=true;}
            else{state.error=result.value() instanceof GitNetworkActions.Rejected rejected?rejected.message():GitNetworkActions.failure(null,result.failure());broker.clear();}
            host.invalidate();
        });host.invalidate();
    }
    void resume(Plan plan){operation(plan.selection().action(),plan.selection());}
    @Override public void action(GitDialogs.Action action){
        var state=ui.gitDialog;if(!networkState(state))return;
        if(action==GitDialogs.Action.CANCEL){cancel();return;}
        if(action==GitDialogs.Action.STOP){hostStop(state.operationId);return;}
        if(action==GitDialogs.Action.EXTERNAL){systemPrompt();return;}
        if(action==GitDialogs.Action.REFRESH&&!state.busy){state.edited(null);state.error="";broker.clear();load(state,(catalog,inputs)->{
            if(state.mode==GitDialogs.Mode.NETWORK){
                String previous=state.refPicker==null?"":state.refPicker.value();
                var fresh=actions.defaults(catalog,inputs.branches(),state.network().action,null,previous);
                applyDefaults(state,actions.refresh(fresh,state.network().action,state.network().sourceRef.text(),state.network().destinationRef.text(),state.network().tag.text(),state.network().upstream));
            }
        });return;}
        if(action!=GitDialogs.Action.APPLY||state.busy||state.loading)return;state.error=state.validation();if(!state.error.isEmpty())return;
        if(state.mode==GitDialogs.Mode.AUTH){broker.reply(state.authentication().prompt.id(),state.authentication().response.text().toCharArray());state.authentication().response.clear();state.loading=true;return;}
        if(state.mode==GitDialogs.Mode.NETWORK){
            switch(actions.apply(state.networkSelection(),state.network().plan,host::dirty)){
                case GitActionDecision.Prepare<Plan> ignored -> prepare(state);
                case GitActionDecision.Confirm<Plan> confirm -> {form=null;broker.clear();host.resolveDirty(confirm.plan());}
                case GitActionDecision.Write<Plan> write -> host.write(write.plan());
            }return;
        }
        if(state.mode==GitDialogs.Mode.REMOTE){host.write(new Change(state.remote().catalog,state.remote().action,state.remote().remoteName.text(),state.remote().fetchUrl.text(),state.remote().pushUrl.text()));return;}
        if(state.mode==GitDialogs.Mode.CREATE)try{var directory=Path.of(state.creation().directory.text()).toAbsolutePath().normalize();host.write(new Creation(state.creation().kind,directory.toUri().toString(),state.creation().url.text(),state.creation().initialBranch.text(),state.creation().openAfter));}catch(IllegalArgumentException invalid){state.error="Invalid destination directory";}
        host.invalidate();
    }
    // Operation Stop still routes through the window's existing operation identity.
    private Consumer<String> stop=ignored->{};
    void onStop(Consumer<String> stop){this.stop=stop;}
    private void hostStop(String id){if(id!=null&&!id.isEmpty())stop.accept(id);}
    @Override public void started(String id){if(form!=null){form.busy=true;form.loading=false;form.operationId=id;reads.cancel();}}
    void finished(RepositoryWrite.Request request,RepositoryWrite.Result result){
        var completion=actions.finished(request,result);if(!completion.relevant())return;
        cancelBroker();broker.clear();if(auth!=null)restoreAuth();var state=form;
        if(state!=null){state.busy=false;state.canStop=false;state.loading=false;state.error=result.message();if(state.mode==GitDialogs.Mode.NETWORK&&!completion.keepReview())state.network().plan=null;}
        if(completion.close())closeForm();
        if(completion.openDirectory()!=null)host.openFolder(Path.of(URI.create(completion.openDirectory())));
        host.invalidate();
    }

    void tick(){
        terminal.collect();
        var challenge=broker.pending();
        if(challenge!=null&&!challenge.answered()&&auth==null){
            parent=ui.gitDialog;var location=parent==null?context()==null?new RepositorySnapshot.Location("file:///","file:///.git/","file:///.git/"):context().location():parent.location;
            auth=new GitDialogs.State(GitDialogs.Mode.AUTH,location);auth.authentication().prompt=challenge.prompt();auth.authentication().text=ListView.wrappedText(List.of(challenge.prompt().message()));ui.gitDialog=auth;host.modal(true);host.invalidate();
        }else if(auth!=null&&(challenge==null||challenge.prompt().id()!=auth.authentication().prompt.id()||challenge.answered()))restoreAuth();
        reads.collect();
        if(form!=null&&!form.busy&&form.mode!=GitDialogs.Mode.CREATE&&!host.current(form.location)){cancel();return;}
        if(form!=null&&form.busy)form.canStop=ui.gitOperation.canStop();
    }
    private void restoreAuth(){if(auth!=null)auth.authentication().response.clear();auth=null;ui.gitDialog=parent;parent=null;host.modal(ui.gitDialog!=null);host.invalidate();}
    private void closeForm(){reads.cancel();form=null;ui.gitDialog=null;host.modal(false);}
    @Override public void cancel(){
        if(auth!=null){if(form!=null&&form.busy)hostStop(form.operationId);cancelBroker();auth.authentication().response.clear();restoreAuth();return;}
        if(form!=null&&form.busy)return;cancelBroker();broker.clear();closeForm();
    }
    boolean ready(){return reads.ready()||terminal.ready()||authenticationReady();}
    private void systemPrompt(){
        if(auth==null||terminal.busy())return;var command=service.authenticationTerminalCommand(auth.authentication().prompt.id());if(command.isEmpty()){auth.error="This authentication request has ended";return;}
        var state=auth;var launch=externalTerminal.prepare(command);terminal.submit(launch::open,result->{if(auth==state&&(!result.succeeded()||!result.value()))state.error=UiSymbols.label("No system terminal is available · enter the response here or configure a helper");host.invalidate();});
    }
    private boolean authenticationReady() {
        var challenge=broker.pending();
        return challenge!=null&&auth==null||auth!=null&&(challenge==null||challenge.answered());
    }
    private void cancelBroker() { broker.cancel();externalTerminal.cancel(); }
    @Override public void close(){cancelBroker();externalTerminal.close();broker.close();reads.close();terminal.close(0);if(auth!=null)auth.authentication().response.clear();}
}
