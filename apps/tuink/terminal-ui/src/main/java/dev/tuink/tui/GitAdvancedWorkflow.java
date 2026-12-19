package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
import dev.tuink.project.git.*;
import dev.tuink.workbench.git.GitToolQueries;
import dev.tuink.workbench.git.GitToolActions;
import dev.tuiframe.widget.DropDown;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Consumer;

/** Extended tools compose the existing read queue, dialogs and repository write owner. */
final class GitAdvancedWorkflow implements GitDialogWorkflow, AutoCloseable {
    enum Tool { SUBMODULE, LFS, SIGNING, BISECT_RUN, SEARCH }
    static final class Draft {
        final Tool tool;final Object action;RepositoryBranches.Request context;
        RepositorySubmodules.Catalog modules;RepositoryLfs.Catalog lfs;RepositorySigning.Settings signing;RepositoryBisect.State bisect;
        RepositoryLocal.Request plan;String reviewed="";
        Draft(Tool tool,Object action){this.tool=tool;this.action=action;}
        void edited(){plan=null;reviewed="";}
        String title(){return switch(tool){case SUBMODULE->UiSymbols.label("Submodule · ")+action.toString().toLowerCase(Locale.ROOT);case LFS->UiSymbols.label("Git LFS · ")+action.toString().toLowerCase(Locale.ROOT);case SIGNING->"Signing";case BISECT_RUN->"Automatic Bisect";case SEARCH->"Search changed text";};}
        List<String> details(){return plan instanceof RepositorySubmodules.Plan p?p.details():plan instanceof RepositoryLfs.Plan p?p.details():plan instanceof RepositorySigning.Plan p?p.details():plan instanceof RepositoryBisectRun.Plan p?p.details():signing!=null?signing.details():bisect!=null?bisect.details():lfs!=null?List.of(lfs.version(),lfs.message(),lfs.entries().size()+" LFS files"):List.of("Review pins the native repository state before a write.");}
    }
    private final GitToolQueries queries;private final dev.tuink.workbench.git.GitPreparation preparation;private final UiSessionState ui;private final GitLocalToolsWorkflow.Host host;
    private final GitReadController reads;private GitDialogs.State form;
    GitAdvancedWorkflow(RepositoryService service,UiSessionState ui,GitLocalToolsWorkflow.Host host){this.queries=new GitToolQueries(service);this.preparation=new dev.tuink.workbench.git.GitPreparation(service);this.ui=ui;this.host=host;this.reads = new GitReadController(ui, host);}
    static boolean form(GitDialogs.State s){return s!=null&&s.mode==GitDialogs.Mode.ADVANCED;}
    static boolean owns(RepositoryWrite.Request p){return p instanceof RepositorySubmodules.Plan||p instanceof RepositoryLfs.Plan||p instanceof RepositorySigning.Plan||p instanceof RepositoryBisectRun.Plan;}
    static DropDown<String> policyPicker(String selected){return new DropDown<>(Arrays.stream(RepositorySigning.Policy.values()).map(p->new DropDown.Option<>(p.name(),p==RepositorySigning.Policy.INHERIT?"Inherit Git":p==RepositorySigning.Policy.SIGN?"Sign":"Unsigned")).toList(),selected);}
    static String key(GitDialogs.State s){return s.advanced().query.text()+"\0"+s.advanced().subject.text()+"\0"+s.advanced().through.text()+"\0"+s.advanced().path.text()+"\0"+s.advanced().workLimit.text()+"\0"+s.advanced().resultLimit.text()+"\0"+(s.sourcePicker==null?"":s.sourcePicker.value())+"\0"+(s.refPicker==null?"":s.refPicker.value())+"\0"+(s.advanced().extraPicker==null?"":s.advanced().extraPicker.value());}
    boolean ready(){return reads.ready();}
    private <T> void read(RepositorySnapshot.Location location, GitReadController.Job<T> job, Consumer<T> accept) {
        reads.read(location, form, job, accept);
    }
    void submodules(){var snapshot=host.repository();if(snapshot==null)return;Object intent=host.intent();read(snapshot.location(),t->queries.modules(preparation.context(snapshot.location(),t),t),c->{if(host.sameIntent(intent))host.show(new GitSubmodulesTab(c,e->open(c,e),host.copy()));});}
    void lfs(){var snapshot=host.repository();if(snapshot==null)return;Object intent=host.intent();read(snapshot.location(),t->queries.lfs(preparation.context(snapshot.location(),t),t),c->{if(host.sameIntent(intent))host.show(new GitLfsTab(c,host.copy()));});}
    void open(RepositorySubmodules.Catalog previous,RepositorySubmodules.Entry selected){Object intent=host.intent();read(previous.context().location(),t->queries.submodule(previous,selected,t),entry->{if(host.sameIntent(intent))host.openFolder(Path.of(URI.create(previous.context().location().workTree())).resolve(entry.path().utf8().orElseThrow()));});}
    void verify(RepositoryRefs.Target selected){var snapshot=host.repository();if(snapshot==null)return;var location=selected==null?snapshot.location():selected.location();Object intent=host.intent();read(location,t->queries.verify(location,selected,t),v->{if(host.sameIntent(intent))host.show(new GitSignatureTab(v,host.copy()));});}
    void start(Tool tool,Object action,RepositorySubmodules.Entry selected,GitPath path){var snapshot=host.repository();if(snapshot==null||tool!=Tool.SEARCH&&!host.writeAvailable())return;
        String pathProblem=GitToolQueries.textPathProblem(path,tool==Tool.SEARCH||tool==Tool.LFS&&(action==RepositoryLfs.Action.TRACK||action==RepositoryLfs.Action.UNTRACK));
        if(!pathProblem.isEmpty()){host.warning(pathProblem);return;}
        var s=new GitDialogs.State(GitDialogs.Mode.ADVANCED,snapshot.location());s.advanced().draft=new Draft(tool,action);s.branch=snapshot.head().label();form=s;ui.gitDialog=s;host.modal(true);
        if(tool==Tool.LFS)s.advanced().subject.set(action==RepositoryLfs.Action.FETCH||action==RepositoryLfs.Action.PULL?"origin":path==null?"*.bin":path.utf8().orElse(""));
        if(tool==Tool.BISECT_RUN){s.advanced().path.set(Path.of(URI.create(s.location.workTree())).toString());s.advanced().workLimit.set("60");s.advanced().resultLimit.set("64");}
        if(tool==Tool.SEARCH){s.advanced().through.set("HEAD");s.advanced().path.set(path==null?"":path.utf8().orElse(""));s.advanced().workLimit.set("300");s.advanced().resultLimit.set("100");}
        refresh(s,selected,true);
    }
    private void refresh(GitDialogs.State s,RepositorySubmodules.Entry selected,boolean seed) {
        s.loading=true;s.error="";s.advanced().draft.edited();var tool=s.advanced().draft.tool;var location=s.location;
        read(location,t->{
            var context=preparation.context(location,t);
            return switch(tool){
                case SUBMODULE -> new GitToolQueries.Inputs(context,queries.modules(context,t),null,null,null);
                case LFS -> new GitToolQueries.Inputs(context,null,queries.lfs(context,t),null,null);
                case SIGNING -> new GitToolQueries.Inputs(context,null,null,queries.signing(context,t),null);
                case BISECT_RUN -> new GitToolQueries.Inputs(context,null,null,null,queries.bisect(context,t));
                case SEARCH -> new GitToolQueries.Inputs(context,null,null,null,null);
            };
        },reply->{if(form!=s)return;var d=s.advanced().draft;d.context=reply.context();
            if(reply.modules()!=null){var c=reply.modules();String previous=s.sourcePicker==null?selected==null?"":selected.path().utf8().orElse(""):s.sourcePicker.value();d.modules=c;var options=c.entries().stream().map(e->new DropDown.Option<>(e.path().utf8().orElse(""),e.path().label())).toList();if(options.isEmpty())options=List.of(new DropDown.Option<>("","No submodules"));String wanted=previous;s.sourcePicker=new DropDown<>(options,options.stream().anyMatch(o->o.value().equals(wanted))?wanted:options.getFirst().value());}
            d.lfs=reply.lfs();
            d.bisect=reply.bisect();
            if(reply.signing()!=null){var settings=reply.signing();d.signing=settings;if(seed){var overrides=settings.overrides();s.advanced().subject.set(overrides.getOrDefault("user.signingkey",""));s.refPicker=new DropDown<>(List.of(new DropDown.Option<>("inherit","Inherit Git"),new DropDown.Option<>("openpgp","OpenPGP"),new DropDown.Option<>("ssh","SSH"),new DropDown.Option<>("x509","X.509")),overrides.getOrDefault("gpg.format","inherit"));s.sourcePicker=policyPicker(GitToolQueries.policy(overrides,"commit.gpgsign").name());s.advanced().extraPicker=policyPicker(GitToolQueries.policy(overrides,"tag.gpgsign").name());}}
            s.loading=false;s.focusRequested=true;});}
    private GitReadController.Job<RepositoryLocal.Request> prepareJob(GitDialogs.State s) {
        try {
            var d=s.advanced().draft;
            return switch(d.tool) {
                case SUBMODULE -> {
                    var entry=d.modules.entries().stream().filter(e->e.path().utf8().orElse("").equals(s.sourcePicker.value())).findFirst().orElseThrow();
                    var spec=new RepositorySubmodules.Spec(d.modules,entry,(RepositorySubmodules.Action)d.action);
                    yield token->preparation.prepare(spec,token);
                }
                case LFS -> {
                    var spec=new RepositoryLfs.Spec(d.lfs,(RepositoryLfs.Action)d.action,s.advanced().subject.text());
                    yield token->preparation.prepare(spec,token);
                }
                case SIGNING -> {
                    var spec=new RepositorySigning.Spec(d.signing,s.refPicker.value(),s.advanced().subject.text(),
                        RepositorySigning.Policy.valueOf(s.sourcePicker.value()),RepositorySigning.Policy.valueOf(s.advanced().extraPicker.value()));
                    yield token->preparation.prepare(spec,token);
                }
                case BISECT_RUN -> {
                    var spec=new RepositoryBisectRun.Spec(d.context,s.advanced().query.text(),GitAdvancedDialog.directory(s),
                        Integer.parseInt(s.advanced().workLimit.text()),Integer.parseInt(s.advanced().resultLimit.text()));
                    yield token->preparation.prepare(spec,token);
                }
                default -> token->{throw new IOException("Search is read only");};
            };
        } catch (RuntimeException invalid) { return token->{throw invalid;}; }
    }
    @Override public void action(GitDialogs.Action action){var s=form;if(s==null||ui.gitDialog!=s)return;if(action==GitDialogs.Action.CANCEL){cancel();return;}if(action==GitDialogs.Action.STOP){host.stop(s.operationId);return;}if(action==GitDialogs.Action.DETAILS){host.details(s.operationId);return;}if(s.loading||s.busy)return;if(action==GitDialogs.Action.REFRESH){refresh(s,null,false);return;}if(action!=GitDialogs.Action.APPLY)return;
        s.error=GitAdvancedDialog.validation(s);if(!s.error.isEmpty())return;String key=key(s);
        if(s.advanced().draft.tool==Tool.SEARCH){s.loading=true;var request=new RepositoryChangedText.Request(s.advanced().draft.context,s.advanced().query.text(),s.advanced().subject.text(),s.advanced().through.text(),s.advanced().path.text().isBlank()?null:new GitPath(s.advanced().path.text().getBytes(StandardCharsets.UTF_8)),Integer.parseInt(s.advanced().workLimit.text()),Integer.parseInt(s.advanced().resultLimit.text()));read(s.location,t->queries.search(request,t),page->{if(form==s){dismiss();host.show(new GitChangedTextTab(page,h->open(page,h),host.copy()));}});return;}
        switch(GitToolActions.apply(s.advanced().draft.plan,s.advanced().draft.reviewed.equals(key),true,host::guard,host::dirty)){
            case GitToolActions.Prepare ignored -> {s.loading=true;read(s.location,prepareJob(s),plan->{if(form==s){s.advanced().draft.plan=plan;s.advanced().draft.reviewed=key;s.loading=false;s.focusRequested=true;}else plan.close();});}
            case GitToolActions.Refused refused -> s.error=refused.message();
            case GitToolActions.Confirm confirm -> {dismiss();host.confirm(confirm.plan());}
            case GitToolActions.Write write -> host.write(write.plan());
        }
    }

    private void open(RepositoryChangedText.Page page,RepositoryChangedText.Hit hit){Object intent=host.intent();var location=page.request().context().location();read(location,t->queries.trees(page,hit,t),trees->{if(host.sameIntent(intent))host.show(new GitTreesTab(trees,host.copy()));});}
    void resume(RepositoryLocal.Request old){Object intent=host.intent();read(old.location(),t->preparation.resumeAdvanced(old,t),plan->{if(host.sameIntent(intent))host.confirm(plan);else plan.close();});}
    @Override public void started(String id){if(form!=null){form.busy=true;form.operationId=id;form.details=true;form.canStop=ui.gitOperation.canStop();}}
    void finished(RepositoryWrite.Result result){if(form==null)return;boolean visible=ui.gitDialog==form;form.busy=false;form.loading=false;form.advanced().draft.edited();if(result.succeeded()||!visible){form=null;if(visible){ui.gitDialog=null;host.modal(false);}}else form.error=result.message();}
    void tick(){reads.collect();if(form!=null){if(form.busy)form.canStop=ui.gitOperation.canStop();else if(!host.current(form.location))cancel();}}
    private void dismiss(){form=null;ui.gitDialog=null;host.modal(false);}
    @Override public void cancel(){if(form!=null&&form.busy)return;reads.cancel();dismiss();host.invalidate();}
    @Override public void close(){reads.close();}
}
