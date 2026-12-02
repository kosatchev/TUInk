package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
import dev.tuink.project.git.*;
import dev.tuiframe.widget.DropDown;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.*;
import java.util.function.Consumer;

/** Worker-owned preparation; all writes use the existing repository operation and document protocol. */
final class GitLocalToolsWorkflow implements AutoCloseable {
    enum Tool { WORKTREE, PATCH, IGNORE, BISECT }
    static final class Draft {
        final Tool tool;final Object action;
        RepositoryBranches.Request context;
        RepositoryWorktrees.Catalog catalog;RepositoryWorktrees.Entry entry;
        RepositoryLocal.Request plan;RepositoryIgnore.Rule rule;
        String reviewed="";
        Draft(Tool tool,Object action,RepositoryBranches.Request context){this.tool=tool;this.action=action;this.context=context;}
        void edited(){if(plan!=null)plan.close();plan=null;rule=null;reviewed="";}
        String title(){return switch(tool){case WORKTREE->UiSymbols.label("Worktree · ")+action.toString().toLowerCase(Locale.ROOT);case PATCH->switch((RepositoryPatchTransfer.Action)action){case EXPORT_DIFF->"Export patch";case IMPORT_PATCH->"Import patch";case EXPORT_COMMITS->"Export commits";case APPLY_SERIES->"Apply commit series";};case IGNORE->"Add to .gitignore";case BISECT->UiSymbols.label("Bisect · ")+action.toString().toLowerCase(Locale.ROOT);};}
        List<String> details(){return plan instanceof RepositoryWorktrees.Plan p?p.details():plan instanceof RepositoryPatchTransfer.Plan p?p.details():plan instanceof RepositoryBisect.Plan p?p.details():rule!=null?List.of("Pattern: "+rule.pattern(),rule.scope(),rule.tracked()?"Already tracked: ignore does not untrack this path":"Untracked path", UiSymbols.label("Edit the ordinary document · Undo / Save / Cancel remain available")):List.of("Review captures native Git state before any write.");}
    }
    interface Host extends GitReadController.Host {
        RepositorySnapshot repository();boolean current(RepositorySnapshot.Location location);boolean writeAvailable();
        Object intent();boolean sameIntent(Object intent);void modal(boolean open);void show(GitTextTab tab);
        void confirm(RepositoryWrite.Request plan);void write(RepositoryWrite.Request plan);boolean dirty(RepositoryLocal.Request plan);
        String guard(RepositoryLocal.Request plan);void openFolder(Path path);void editIgnore(RepositoryIgnore.Rule rule);
        void conflicts();void stop(String id);void details(String id);void warning(String text);void invalidate();Consumer<String> copy();
    }
    private final RepositoryService service;private final dev.tuink.workbench.git.GitPreparation preparation;private final UiSessionState ui;private final Host host;
    private final GitReadController reads;private GitDialogs.State form;
    GitLocalToolsWorkflow(RepositoryService service,UiSessionState ui,Host host){this.service=service;this.preparation=new dev.tuink.workbench.git.GitPreparation(service);this.ui=ui;this.host=host;this.reads = new GitReadController(ui, host);}
    static boolean form(GitDialogs.State state){return state!=null&&state.mode==GitDialogs.Mode.LOCAL_TOOLS;}
    boolean ready(){return reads.ready();}
    private <T> void read(RepositorySnapshot.Location location, GitReadController.Job<T> job, Consumer<T> accept) {
        reads.read(location, form, job, accept);
    }
    private RepositoryBranches.Request fresh(RepositorySnapshot.Location location,java.util.function.BooleanSupplier token)throws IOException {
        var r=service.status(location.workTree(),token);if(r instanceof RepositoryService.Ready ready&&ready.snapshot().location().equals(location))return new RepositoryBranches.Request(location,ready.snapshot().head());throw new IOException("Repository context changed");
    }
    private RepositoryWorktrees.Catalog catalog(RepositoryBranches.Request context,java.util.function.BooleanSupplier token)throws IOException {
        var r=service.worktrees(context,token);if(r instanceof RepositoryWorktrees.CatalogReady ready)return ready.catalog();throw new IOException(r instanceof RepositoryWorktrees.Failure f?f.message():"Worktrees unavailable");
    }
    void worktrees(){var s=host.repository();if(s==null||ui.gitWriteBusy)return;Object intent=host.intent();read(s.location(),t->catalog(fresh(s.location(),t),t),c->{if(host.sameIntent(intent))host.show(new GitWorktreesTab(c,this::openWorktree,host.copy()));});}
    private void openWorktree(RepositoryWorktrees.Entry entry){var s=host.repository();if(s==null)return;Object intent=host.intent();read(s.location(),t->catalog(fresh(s.location(),t),t),c->{if(!host.sameIntent(intent))return;if(c.entries().contains(entry)&&!entry.bare()&&!entry.missing())host.openFolder(Path.of(URI.create(entry.directory())));else host.warning("Worktree changed; Refresh before Open");});}
    void bisectStatus(){var s=host.repository();if(s==null||ui.gitWriteBusy)return;Object intent=host.intent();read(s.location(),t->{var r=service.bisectState(fresh(s.location(),t),t);if(r instanceof RepositoryBisect.StateReady ready)return ready.state();throw new IOException(r instanceof RepositoryBisect.Failure f?f.message():"Bisect unavailable");},state->{if(host.sameIntent(intent))host.show(new GitBisectTab(state,host.copy()));});}
    void worktree(RepositoryWorktrees.Action action,RepositoryWorktrees.Entry entry){open(Tool.WORKTREE,action,entry,null);}
    void patch(RepositoryPatchTransfer.Action action,GitPath selected){open(Tool.PATCH,action,null,selected);}
    void ignore(GitPath selected){open(Tool.IGNORE,"ignore",null,selected);}
    void bisect(RepositoryBisect.Action action){open(Tool.BISECT,action,null,null);}
    private void open(Tool tool,Object action,RepositoryWorktrees.Entry entry,GitPath selected){
        if(selected!=null&&selected.utf8().isEmpty()&&(tool==Tool.PATCH||tool==Tool.IGNORE)) {
            host.warning("This action requires a UTF-8 path; the selected native filename cannot be used as a text filter");return;
        }
        if(!host.writeAvailable())return;var snapshot=host.repository();if(snapshot==null)return;reads.cancel();
        var s=new GitDialogs.State(GitDialogs.Mode.LOCAL_TOOLS,snapshot.location());s.local().draft=new Draft(tool,action,new RepositoryBranches.Request(snapshot.location(),snapshot.head()));s.local().draft.entry=entry;
        s.branch=snapshot.head().label();var root=Path.of(URI.create(snapshot.location().workTree()));
        switch(tool){
            case WORKTREE->{s.local().source.set(action==RepositoryWorktrees.Action.CREATE?snapshot.head().kind()==RepositorySnapshot.HeadKind.BRANCH?snapshot.head().name():"HEAD":"");if(action==RepositoryWorktrees.Action.MOVE||action==RepositoryWorktrees.Action.REPAIR)s.local().file.set(entry==null?"":Path.of(URI.create(entry.directory())).toString());}
            case PATCH->{s.local().file.set(root.resolve(action==RepositoryPatchTransfer.Action.EXPORT_COMMITS||action==RepositoryPatchTransfer.Action.APPLY_SERIES?"commits.mbox":"changes.patch").toString());s.local().source.set(action==RepositoryPatchTransfer.Action.EXPORT_COMMITS?"HEAD^":"");s.local().destination.set("HEAD");
                s.refPicker=new DropDown<>(List.of(new DropDown.Option<>("WORKING","Working tree"),new DropDown.Option<>("INDEX","Index"),new DropDown.Option<>("BOTH","Both")),action==RepositoryPatchTransfer.Action.APPLY_SERIES||action==RepositoryPatchTransfer.Action.EXPORT_COMMITS?"BOTH":"WORKING");if(selected!=null)s.local().detail.set(selected.utf8().orElse(""));}
            case IGNORE->{s.local().source.set(selected==null?"":selected.utf8().orElse(""));s.local().file.set(root.resolve(".gitignore").toString());}
            case BISECT->{s.local().source.set("HEAD~1");s.local().destination.set("HEAD");}
        }
        form=s;ui.gitDialog=s;host.modal(true);refresh(s);
    }
    private void refresh(GitDialogs.State s){String selected=s.sourcePicker==null?s.local().draft.entry==null?"":s.local().draft.entry.directory():s.sourcePicker.value();s.loading=true;s.error="";s.local().draft.edited();var location=s.location;var tool=s.local().draft.tool;read(location,t->{var context=fresh(location,t);return new Object[]{context,tool==Tool.WORKTREE?catalog(context,t):null};},v->{if(form!=s)return;s.local().draft.context=(RepositoryBranches.Request)v[0];s.branch=s.local().draft.context.head().label();
        if(v[1] instanceof RepositoryWorktrees.Catalog c){s.local().draft.catalog=c;s.local().draft.entry=c.entries().stream().filter(e->e.directory().equals(selected)).findFirst().orElse(null);
            if(s.local().draft.action!=RepositoryWorktrees.Action.CREATE&&s.local().draft.action!=RepositoryWorktrees.Action.PRUNE){var entries=c.entries().stream().filter(e->!e.main()&&!e.bare()).toList();var options=new ArrayList<DropDown.Option<String>>();options.add(new DropDown.Option<>("","Select a linked worktree"));for(var e:entries)options.add(new DropDown.Option<>(e.directory(),GitPath.display(Path.of(URI.create(e.directory())).toString())));s.sourcePicker=new DropDown<>(options,s.local().draft.entry==null?"":s.local().draft.entry.directory());}}
        s.loading=false;s.focusRequested=true;
    });}
    static String key(GitDialogs.State s){return String.join("\0",s.local().source.text(),s.local().destination.text(),s.local().file.text(),s.local().detail.text(),s.refPicker==null?"":s.refPicker.value(),s.sourcePicker==null?"":s.sourcePicker.value());}
    static String uri(GitDialogs.State s){return Path.of(URI.create(s.location.workTree())).resolve(s.local().file.text()).toAbsolutePath().normalize().toUri().toString();}
    private GitReadController.Job<RepositoryLocal.Request> prepareJob(GitDialogs.State s) {
        try {
            var d=s.local().draft;
            return switch(d.tool) {
                case WORKTREE -> {
                    var entry=s.sourcePicker==null?d.entry:d.catalog.entries().stream().filter(x->x.directory().equals(s.sourcePicker.value())).findFirst().orElse(null);
                    var spec=new RepositoryWorktrees.Spec(d.catalog,(RepositoryWorktrees.Action)d.action,entry,
                        s.local().file.text().isBlank()?"":uri(s),s.local().source.text(),s.local().destination.text(),s.local().detail.text());
                    yield token->preparation.prepare(spec,token);
                }
                case PATCH -> {
                    var action=(RepositoryPatchTransfer.Action)d.action;
                    var path=s.local().detail.text().isBlank()?null:new GitPath(s.local().detail.text().getBytes(StandardCharsets.UTF_8));
                    var spec=new RepositoryPatchTransfer.Spec(d.context,action,uri(s),RepositoryPatchTransfer.Scope.valueOf(s.refPicker.value()),
                        action==RepositoryPatchTransfer.Action.EXPORT_COMMITS?s.local().source.text():"",
                        action==RepositoryPatchTransfer.Action.EXPORT_COMMITS?s.local().destination.text():"",path);
                    yield token->preparation.prepare(spec,token);
                }
                case BISECT -> {
                    var spec=new RepositoryBisect.Spec(d.context,(RepositoryBisect.Action)d.action,s.local().source.text(),s.local().destination.text());
                    yield token->preparation.prepare(spec,token);
                }
                default -> token->{throw new IOException("Not a repository write");};
            };
        } catch (RuntimeException invalid) { return token->{throw invalid;}; }
    }
    void action(GitDialogs.Action action){var s=form;if(s==null||ui.gitDialog!=s)return;if(action==GitDialogs.Action.CANCEL){cancel();return;}if(action==GitDialogs.Action.STOP){host.stop(s.operationId);return;}if(action==GitDialogs.Action.DETAILS){host.details(s.operationId);return;}if(s.loading||s.busy)return;
        if(action==GitDialogs.Action.REFRESH){refresh(s);return;}
        if(action==GitDialogs.Action.EXTERNAL&&s.local().draft.plan instanceof RepositoryPatchTransfer.Plan plan){dismiss();host.show(new GitPatchTransferTab(plan,host.copy()));return;}
        if(action!=GitDialogs.Action.APPLY)return;s.error=GitLocalToolsDialog.validation(s);if(!s.error.isEmpty())return;String key=key(s);
        if(s.local().draft.tool==Tool.IGNORE){if(s.local().draft.rule!=null&&s.local().draft.reviewed.equals(key)){var rule=s.local().draft.rule;dismiss();host.editIgnore(rule);return;}s.loading=true;var context=s.local().draft.context;var path=new GitPath(s.local().source.text().getBytes(StandardCharsets.UTF_8));var file=uri(s);read(s.location,t->{var r=service.prepareIgnore(context,path,file,t);if(r instanceof RepositoryIgnore.Ready ready)return ready.rule();throw new IOException(r instanceof RepositoryIgnore.Failure f?f.message():"Ignore rule unavailable");},rule->{if(form==s){s.local().draft.rule=rule;s.local().draft.reviewed=key;s.loading=false;s.focusRequested=true;}});return;}
        if(s.local().draft.plan==null||!s.local().draft.reviewed.equals(key)){s.loading=true;s.local().draft.edited();read(s.location,prepareJob(s),plan->{if(form==s){s.local().draft.plan=plan;s.local().draft.reviewed=key;s.loading=false;s.focusRequested=true;}else plan.close();});return;}
        apply(s.local().draft.plan);
    }
    void apply(RepositoryLocal.Request plan){if(!host.writeAvailable())return;String refusal=host.guard(plan);if(!refusal.isEmpty()){MessageRouting.deliver(refusal,form!=null&&ui.gitDialog==form&&host.dialogVisible(form),text->form.error=text,host::error);return;}if(host.dirty(plan)){dismiss();host.confirm(plan);}else if(form!=null)host.write(plan);else host.confirm(plan);}
    void messages(RepositoryPatchTransfer.Plan plan){var tab=new GitFileTab(List.of(plan.label(),plan.commitCount()+" commit messages and patch details"),plan.details().stream().map(v->v+"\n").toList(),"",-1,host.copy()){@Override public String qualifier(){return "Patch messages";}@Override String status(){return UiSymbols.label("Commit series · Ctrl+F Find · Ctrl+C Copy");}};tab.repositoryDirectory=Path.of(URI.create(plan.location().workTree()));host.show(tab);}
    void resume(RepositoryLocal.Request previous){Object intent=host.intent();previous.close();read(previous.location(),t->preparation.resumeLocal(previous,t),next->{if(host.sameIntent(intent))host.confirm(next);else next.close();});}
    void started(String id){if(form!=null){form.busy=true;form.operationId=id;form.details=true;form.canStop=ui.gitOperation.canStop();}}
    void finished(RepositoryWrite.Result result){if(form==null)return;boolean visible=ui.gitDialog==form;form.busy=false;form.loading=false;form.local().draft.edited();if(result.succeeded()||!visible){form=null;if(visible){ui.gitDialog=null;host.modal(false);}}else form.error=result.message();}
    private void dismiss(){form=null;ui.gitDialog=null;host.modal(false);}
    void tick(){reads.collect();if(form!=null){if(form.busy)form.canStop=ui.gitOperation.canStop();else if(!host.current(form.location))cancel();}}
    void cancel(){if(form!=null&&form.busy)return;if(form!=null)form.local().draft.edited();reads.cancel();dismiss();host.invalidate();}
    @Override public void close(){reads.close();if(form!=null&&!form.busy)form.local().draft.edited();}
}
