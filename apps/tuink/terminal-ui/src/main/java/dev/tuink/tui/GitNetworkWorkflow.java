package dev.tuink.tui;

import dev.tuink.workbench.concurrent.DocumentIoController;
import dev.tuiframe.text.UiSymbols;
import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryNetwork.*;
import dev.tuiframe.widget.*;
import java.nio.file.*;
import java.net.URI;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.*;

/** Network forms, authentication and creation share the existing Git modal and write-operation owner. */
final class GitNetworkWorkflow implements AutoCloseable {
    interface Host extends GitReadController.Host {
        RepositorySnapshot repository();boolean current(RepositorySnapshot.Location location);boolean writeAvailable();
        void write(RepositoryWrite.Request request);void modal(boolean open);void invalidate();void warning(String message);
        void remotes(Catalog catalog);void resolveDirty(Plan plan);boolean dirty(Plan plan);void openFolder(Path folder);
        String directory();String selectedRemote();
    }
    private final RepositoryService service;
    private final UiSessionState ui;
    private final Host host;
    private final GitReadController reads;
    private final DocumentIoController terminal=new DocumentIoController();
    private final dev.tuink.workbench.git.GitAuthenticationBroker broker;
    private GitDialogs.State form,auth,parent;
    private Selection resumeSelection;
    private volatile Process external;
    static boolean networkState(GitDialogs.State state){return state!=null&&switch(state.mode){case NETWORK,REMOTE,CREATE,AUTH->true;default->false;};}
    GitNetworkWorkflow(RepositoryService service,UiSessionState ui,Host host){this.service=service;this.ui=ui;this.host=host;this.broker=new dev.tuink.workbench.git.GitAuthenticationBroker(host::invalidate);this.reads=new GitReadController(ui,host);service.networkAuthentication(broker);}
    private RepositoryBranches.Request context(){var snapshot=host.repository();return snapshot==null?null:new RepositoryBranches.Request(snapshot.location(),snapshot.head());}
    void remotes(){
        var context=context();if(context==null){host.warning("No Git repository");return;}var token=reads.begin();
        reads.submit(token, context.location(), ()->{return service.remotes(context,token);},result->{

            if(result.succeeded()&&result.value() instanceof CatalogReady ready)host.remotes(ready.catalog());else host.warning(failure(result.value(),result.failure()));
        });host.invalidate();
    }
    void remote(ConfigAction action){
        if(!host.writeAvailable())return;var context=context();if(context==null){host.warning("No Git repository");return;}
        var state=new GitDialogs.State(GitDialogs.Mode.REMOTE,context.location());state.remote().action=action;state.branch=context.head().label();String selected=host.selectedRemote();
        open(state);load(state,catalog->{
            var remote=selected==null?catalog.remotes().stream().filter(Remote::local).findFirst().orElse(null):catalog.remote(selected);
            if(action!=ConfigAction.ADD){if(remote==null||!remote.local()){state.error="Select a local remote in Remotes";return;}state.remote().remoteName.set(remote.name());
                String fetch=remote.destination(false),push=remote.destination(true);state.remote().fetchUrl.set(fetch.contains("***")?"":fetch);state.remote().pushUrl.set(push.equals(fetch)||push.contains("***")?"":push);
                if(fetch.contains("***")||push.contains("***"))state.error=UiSymbols.label("Credentials are hidden · enter clean URLs; empty Push URL uses Fetch URL");
            }
        });
    }
    void operation(Action action){
        if(!host.writeAvailable())return;var context=context();if(context==null){host.warning("No Git repository");return;}
        var state=new GitDialogs.State(GitDialogs.Mode.NETWORK,context.location());state.network().action=action;state.branch=context.head().label();
        var ref=ui.gitSelection.refTarget();String selected=host.selectedRemote();
        state.network().sourceRef.set(ref!=null&&ref.local()?ref.name():context.head().kind()==RepositorySnapshot.HeadKind.BRANCH?context.head().name():"");
        state.network().destinationRef.set(context.head().kind()==RepositorySnapshot.HeadKind.BRANCH?context.head().name():"");
        if(ref!=null&&ref.tag())state.network().tag.set(ref.name());
        open(state);load(state,catalog->{
            var options=catalog.remotes().stream().filter(Remote::local).map(r->new DropDown.Option<>(r.name(),r.name())).toList();
            if(options.isEmpty())options=List.of(new DropDown.Option<>("","No local remotes"));
            String initial=selected!=null&&catalog.remote(selected)!=null&&catalog.remote(selected).local()?selected:
                catalog.remotes().stream().filter(Remote::local).filter(r->context.head().upstream().startsWith(r.name()+"/")).map(Remote::name).findFirst().orElse(options.getFirst().value());
            state.refPicker=new DropDown<>(options,initial);
            if(catalog.upstreamRemote().equals(initial)&&!catalog.upstreamRef().isEmpty())state.network().destinationRef.set(catalog.upstreamRef().replaceFirst("^refs/heads/",""));
            if(ref!=null&&ref.remote())for(var remote:catalog.remotes())if(ref.name().startsWith(remote.name()+"/")){state.refPicker.setValue(remote.name());state.network().destinationRef.set(ref.name().substring(remote.name().length()+1));break;}
        });
    }
    void creation(CreationKind kind){
        if(!host.writeAvailable())return;String directory=host.directory();if(directory==null)directory=Path.of(System.getProperty("user.dir")).toUri().toString();
        var location=new RepositorySnapshot.Location(directory,directory.endsWith("/")?directory+".git/":directory+"/.git/",directory.endsWith("/")?directory+".git/":directory+"/.git/");
        var state=new GitDialogs.State(GitDialogs.Mode.CREATE,location);state.creation().kind=kind;state.creation().directory.set(Path.of(URI.create(directory)).resolve(kind==CreationKind.CLONE?"repository":"new-repository").toString());state.creation().initialBranch.set(kind==CreationKind.INIT?"main":"");open(state);
    }
    private void open(GitDialogs.State state){reads.cancel();broker.clear();form=state;ui.gitDialog=state;host.modal(true);host.invalidate();}
    private void load(GitDialogs.State state,Consumer<Catalog> accept){
        state.loading=true;var token=reads.begin();var context=context();
        reads.submit(token, state.location, ()->{
            var observed=service.status(state.location.workTree(),token);
            if(!(observed instanceof RepositoryService.Ready ready)||!ready.snapshot().location().equals(state.location))return new Object[]{new Failure(RepositoryService.Problem.COMMAND_FAILED,"Repository context changed"),null};
            var actual=new RepositoryBranches.Request(ready.snapshot().location(),ready.snapshot().head());
            return new Object[]{service.remotes(actual,token),state.mode==GitDialogs.Mode.NETWORK?service.branches(actual,token):null};
        },result->{
            if(form!=state)return;state.loading=false;
            if(result.succeeded()&&result.value()[0] instanceof CatalogReady ready){state.networkCatalog(ready.catalog());state.branch=ready.catalog().context().head().label();accept.accept(ready.catalog());
                if(result.value()[1] instanceof RepositoryBranches.CatalogReady branches){
                    state.network().availableTags=branches.catalog().tags().stream().map(RepositoryBranches.Tag::name).toList();state.network().tagsLimited=branches.catalog().truncated();
                    var names=state.network().action==Action.PUSH_TAGS?state.network().availableTags:branches.catalog().refs().stream().filter(r->r.scope()==RepositoryBranches.Scope.LOCAL).map(RepositoryBranches.Ref::name).toList();
                    if(!names.isEmpty()&&((state.network().action==Action.PUSH||state.network().action==Action.PUSH_LEASE)||state.network().action==Action.PUSH_TAGS)){String value=(state.network().action==Action.PUSH||state.network().action==Action.PUSH_LEASE)?state.network().sourceRef.text():state.network().tag.text();if(!names.contains(value))value=names.getFirst();state.sourcePicker=new DropDown<>(names.stream().map(n->new DropDown.Option<>(n,n)).toList(),value);if((state.network().action==Action.PUSH||state.network().action==Action.PUSH_LEASE))state.network().sourceRef.set(value);else state.network().tag.set(value);}
                }
                if(resumeSelection!=null){var resume=resumeSelection;resumeSelection=null;state.refPicker.setValue(resume.remote());state.network().sourceRef.set(resume.sourceRef().replaceFirst("^refs/heads/",""));state.network().destinationRef.set(resume.destinationRef().replaceFirst("^refs/(heads|tags)/",""));state.network().upstream=resume.setUpstream();if(!resume.tags().isEmpty())state.network().tag.set(resume.tags().getFirst());if(state.sourcePicker!=null)state.sourcePicker.setValue((state.network().action==Action.PUSH||state.network().action==Action.PUSH_LEASE)?state.network().sourceRef.text():state.network().tag.text());}
                state.focusRequested=true;}

            else state.error=failure(result.succeeded()?result.value()[0]:null,result.failure());host.invalidate();
        });host.invalidate();
    }
    private void prepare(GitDialogs.State state){
        state.loading=true;state.error="";state.network().plan=null;var token=reads.begin();var selection=state.networkSelection();
        reads.submit(token, state.location, ()->{return service.prepareNetwork(selection,broker,token);},result->{
            if(form!=state)return;state.loading=false;
            if(result.succeeded()&&result.value() instanceof PlanReady ready){state.network().plan=ready.plan();state.focusRequested=true;}
            else {state.error=failure(result.value(),result.failure());broker.clear();}
            host.invalidate();
        });host.invalidate();
    }
    private static String failure(Object value,Exception failure){return value instanceof Failure failed?failed.message():failure==null?"Git network request is unavailable":"Git network request failed";}
    void resume(Plan plan){resumeSelection=plan.selection();operation(plan.selection().action());}
    void action(GitDialogs.Action action){
        var state=ui.gitDialog;if(!networkState(state))return;
        if(action==GitDialogs.Action.CANCEL){cancel();return;}
        if(action==GitDialogs.Action.STOP){hostStop(state.operationId);return;}
        if(action==GitDialogs.Action.EXTERNAL){systemPrompt();return;}
        if(action==GitDialogs.Action.REFRESH&&!state.busy){state.edited(null);state.error="";broker.clear();load(state,catalog->{
            if(state.mode==GitDialogs.Mode.NETWORK){String previous=state.refPicker==null?"":state.refPicker.value();var names=catalog.remotes().stream().filter(Remote::local).map(Remote::name).toList();if(names.isEmpty())names=List.of("");String chosen=names.contains(previous)?previous:names.getFirst();state.refPicker=new DropDown<>(names.stream().map(n->new DropDown.Option<>(n,n.isEmpty()?"No local remotes":n)).toList(),chosen);}
        });return;}
        if(action!=GitDialogs.Action.APPLY||state.busy||state.loading)return;state.error=state.validation();if(!state.error.isEmpty())return;
        if(state.mode==GitDialogs.Mode.AUTH){broker.reply(state.authentication().prompt.id(),state.authentication().response.text().toCharArray());state.authentication().response.clear();state.loading=true;return;}
        if(state.mode==GitDialogs.Mode.NETWORK){if(state.network().plan==null||!state.networkSelection().equals(state.network().plan.selection())){prepare(state);return;}if(state.network().plan.changesFiles()&&host.dirty(state.network().plan)){form=null;broker.clear();host.resolveDirty(state.network().plan);return;}host.write(state.network().plan);return;}
        if(state.mode==GitDialogs.Mode.REMOTE){host.write(new Change(state.remote().catalog,state.remote().action,state.remote().remoteName.text(),state.remote().fetchUrl.text(),state.remote().pushUrl.text()));return;}
        if(state.mode==GitDialogs.Mode.CREATE)try{var directory=Path.of(state.creation().directory.text()).toAbsolutePath().normalize();host.write(new Creation(state.creation().kind,directory.toUri().toString(),state.creation().url.text(),state.creation().initialBranch.text(),state.creation().openAfter));}catch(IllegalArgumentException invalid){state.error="Invalid destination directory";}
        host.invalidate();
    }
    // Operation Stop still routes through the window's existing operation identity.
    private Consumer<String> stop=ignored->{};
    void onStop(Consumer<String> stop){this.stop=stop;}
    private void hostStop(String id){if(id!=null&&!id.isEmpty())stop.accept(id);}
    void started(String id){if(form!=null){form.busy=true;form.loading=false;form.operationId=id;reads.cancel();}}
    void finished(RepositoryWrite.Request request,RepositoryWrite.Result result){
        if(!(request instanceof Plan||request instanceof Change||request instanceof Creation))return;
        cancelBroker();broker.clear();if(auth!=null)restoreAuth();var state=form;if(state!=null){state.busy=false;state.canStop=false;state.loading=false;state.error=result.message();if(state.mode==GitDialogs.Mode.NETWORK&&(state.network().action!=Action.PUSH_LEASE||result.succeeded()))state.network().plan=null;}
        if(result.succeeded()){
            closeForm();if(request instanceof Creation creation&&creation.openAfter())host.openFolder(Path.of(URI.create(creation.directory())));
        }host.invalidate();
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
    void cancel(){
        if(auth!=null){if(form!=null&&form.busy)hostStop(form.operationId);cancelBroker();auth.authentication().response.clear();restoreAuth();return;}
        if(form!=null&&form.busy)return;cancelBroker();broker.clear();closeForm();
    }
    boolean ready(){return reads.ready()||terminal.ready()||authenticationReady();}
    private void systemPrompt(){
        if(auth==null||terminal.busy())return;var command=service.authenticationTerminalCommand(auth.authentication().prompt.id());if(command.isEmpty()){auth.error="This authentication request has ended";return;}
        var state=auth;terminal.submit(()->{
            for(String[] prefix:List.of(new String[]{"konsole","--separate","--nofork","-e"},new String[]{"x-terminal-emulator","-e"},new String[]{"xterm","-e"})){
                var args=new ArrayList<>(List.of(prefix));args.addAll(command);try{external=new ProcessBuilder(args).start();if(!external.waitFor(200,TimeUnit.MILLISECONDS)||external.exitValue()==0)return true;}catch(java.io.IOException unavailable){}
            }return false;
        },result->{if(auth==state&&(!result.succeeded()||!result.value()))state.error=UiSymbols.label("No system terminal is available · enter the response here or configure a helper");host.invalidate();});
    }
    private boolean authenticationReady() {
        var challenge=broker.pending();
        return challenge!=null&&auth==null||auth!=null&&(challenge==null||challenge.answered());
    }
    private void cancelBroker() {
        broker.cancel();var child=external;
        if(child!=null&&child.isAlive()){child.toHandle().descendants().forEach(ProcessHandle::destroy);child.destroy();}
        external=null;
    }
    @Override public void close(){cancelBroker();broker.close();reads.close();terminal.close(0);if(auth!=null)auth.authentication().response.clear();}
}
