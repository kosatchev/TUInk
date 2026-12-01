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
    interface Host extends GitMessageHost {
        RepositorySnapshot repository();boolean current(RepositorySnapshot.Location location);boolean writeAvailable();
        Object intent();boolean sameIntent(Object intent);void modal(boolean open);void show(GitTextTab tab);
        void confirm(RepositoryWrite.Request plan);void write(RepositoryWrite.Request plan);boolean dirty(RepositoryLocal.Request plan);
        String guard(RepositoryLocal.Request plan);void openFolder(Path path);void editIgnore(RepositoryIgnore.Rule rule);
        void conflicts();void stop(String id);void details(String id);void warning(String text);void invalidate();Consumer<String> copy();
    }
    private final RepositoryService service;private final UiSessionState ui;private final Host host;
    private final DocumentIoController reads=new DocumentIoController();private volatile long nonce;private volatile boolean closed;private GitDialogs.State form;
    GitLocalToolsWorkflow(RepositoryService service,UiSessionState ui,Host host){this.service=service;this.ui=ui;this.host=host;}
    static boolean form(GitDialogs.State state){return state!=null&&state.mode==GitDialogs.Mode.LOCAL_TOOLS;}
    boolean ready(){return reads.ready();}
    @FunctionalInterface private interface Job<T>{T run(long token)throws Exception;}
    private <T> void read(RepositorySnapshot.Location location,Job<T> job,Consumer<T> accept){
        long token=++nonce;reads.cancelRead();reads.submit(()->{try{return job.run(token);}finally{host.invalidate();}},r->{
            if(closed||token!=nonce||!host.current(location)){discard(r.value());return;}
            if(r.succeeded())accept.accept(r.value());else {String message=r.failure()==null?"Local Git tool failed":Objects.toString(r.failure().getMessage(),"Local Git tool failed");MessageRouting.deliver(message,form!=null&&ui.gitDialog==form&&host.dialogVisible(form),text->{form.loading=false;form.error=text;},host::error);}
            host.invalidate();
        },GitLocalToolsWorkflow::discard);host.invalidate();
    }
    private static void discard(Object value){if(value instanceof RepositoryWrite.Request request)request.close();}
    private RepositoryBranches.Request fresh(RepositorySnapshot.Location location,long token)throws IOException {
        var r=service.status(location.workTree(),()->closed||nonce!=token);if(r instanceof RepositoryService.Ready ready&&ready.snapshot().location().equals(location))return new RepositoryBranches.Request(location,ready.snapshot().head());throw new IOException("Repository context changed");
    }
    private RepositoryWorktrees.Catalog catalog(RepositoryBranches.Request context,long token)throws IOException {
        var r=service.worktrees(context,()->closed||nonce!=token);if(r instanceof RepositoryWorktrees.CatalogReady ready)return ready.catalog();throw new IOException(r instanceof RepositoryWorktrees.Failure f?f.message():"Worktrees unavailable");
    }
    void worktrees(){var s=host.repository();if(s==null||ui.gitWriteBusy)return;Object intent=host.intent();read(s.location(),t->catalog(fresh(s.location(),t),t),c->{if(host.sameIntent(intent))host.show(new GitWorktreesTab(c,this::openWorktree,host.copy()));});}
    private void openWorktree(RepositoryWorktrees.Entry entry){var s=host.repository();if(s==null)return;Object intent=host.intent();read(s.location(),t->catalog(fresh(s.location(),t),t),c->{if(!host.sameIntent(intent))return;if(c.entries().contains(entry)&&!entry.bare()&&!entry.missing())host.openFolder(Path.of(URI.create(entry.directory())));else host.warning("Worktree changed; Refresh before Open");});}
    void bisectStatus(){var s=host.repository();if(s==null||ui.gitWriteBusy)return;Object intent=host.intent();read(s.location(),t->{var r=service.bisectState(fresh(s.location(),t),()->closed||nonce!=t);if(r instanceof RepositoryBisect.StateReady ready)return ready.state();throw new IOException(r instanceof RepositoryBisect.Failure f?f.message():"Bisect unavailable");},state->{if(host.sameIntent(intent))host.show(new GitBisectTab(state,host.copy()));});}
    void worktree(RepositoryWorktrees.Action action,RepositoryWorktrees.Entry entry){open(Tool.WORKTREE,action,entry,null);}
    void patch(RepositoryPatchTransfer.Action action,GitPath selected){open(Tool.PATCH,action,null,selected);}
    void ignore(GitPath selected){open(Tool.IGNORE,"ignore",null,selected);}
    void bisect(RepositoryBisect.Action action){open(Tool.BISECT,action,null,null);}
    private void open(Tool tool,Object action,RepositoryWorktrees.Entry entry,GitPath selected){
        if(selected!=null&&selected.utf8().isEmpty()&&(tool==Tool.PATCH||tool==Tool.IGNORE)) {
            host.warning("This action requires a UTF-8 path; the selected native filename cannot be used as a text filter");return;
        }
        if(!host.writeAvailable())return;var snapshot=host.repository();if(snapshot==null)return;++nonce;reads.cancelRead();
        var s=new GitDialogs.State(GitDialogs.Mode.LOCAL_TOOLS,snapshot.location());s.local=new Draft(tool,action,new RepositoryBranches.Request(snapshot.location(),snapshot.head()));s.local.entry=entry;
        s.branch=snapshot.head().label();var root=Path.of(URI.create(snapshot.location().workTree()));
        switch(tool){
            case WORKTREE->{s.name.set(action==RepositoryWorktrees.Action.CREATE?snapshot.head().kind()==RepositorySnapshot.HeadKind.BRANCH?snapshot.head().name():"HEAD":"");if(action==RepositoryWorktrees.Action.MOVE||action==RepositoryWorktrees.Action.REPAIR)s.path.set(entry==null?"":Path.of(URI.create(entry.directory())).toString());}
            case PATCH->{s.path.set(root.resolve(action==RepositoryPatchTransfer.Action.EXPORT_COMMITS||action==RepositoryPatchTransfer.Action.APPLY_SERIES?"commits.mbox":"changes.patch").toString());s.name.set(action==RepositoryPatchTransfer.Action.EXPORT_COMMITS?"HEAD^":"");s.email.set("HEAD");
                s.refPicker=new DropDown<>(List.of(new DropDown.Option<>("WORKING","Working tree"),new DropDown.Option<>("INDEX","Index"),new DropDown.Option<>("BOTH","Both")),action==RepositoryPatchTransfer.Action.APPLY_SERIES||action==RepositoryPatchTransfer.Action.EXPORT_COMMITS?"BOTH":"WORKING");if(selected!=null)s.summary.set(selected.utf8().orElse(""));}
            case IGNORE->{s.name.set(selected==null?"":selected.utf8().orElse(""));s.path.set(root.resolve(".gitignore").toString());}
            case BISECT->{s.name.set("HEAD~1");s.email.set("HEAD");}
        }
        form=s;ui.gitDialog=s;host.modal(true);refresh(s);
    }
    private void refresh(GitDialogs.State s){String selected=s.sourcePicker==null?s.local.entry==null?"":s.local.entry.directory():s.sourcePicker.value();s.loading=true;s.error="";s.local.edited();read(s.location,t->{var context=fresh(s.location,t);return new Object[]{context,s.local.tool==Tool.WORKTREE?catalog(context,t):null};},v->{if(form!=s)return;s.local.context=(RepositoryBranches.Request)v[0];s.branch=s.local.context.head().label();
        if(v[1] instanceof RepositoryWorktrees.Catalog c){s.local.catalog=c;s.local.entry=c.entries().stream().filter(e->e.directory().equals(selected)).findFirst().orElse(null);
            if(s.local.action!=RepositoryWorktrees.Action.CREATE&&s.local.action!=RepositoryWorktrees.Action.PRUNE){var entries=c.entries().stream().filter(e->!e.main()&&!e.bare()).toList();var options=new ArrayList<DropDown.Option<String>>();options.add(new DropDown.Option<>("","Select a linked worktree"));for(var e:entries)options.add(new DropDown.Option<>(e.directory(),GitPath.display(Path.of(URI.create(e.directory())).toString())));s.sourcePicker=new DropDown<>(options,s.local.entry==null?"":s.local.entry.directory());}}
        s.loading=false;s.focusRequested=true;
    });}
    static String key(GitDialogs.State s){return String.join("\0",s.name.text(),s.email.text(),s.path.text(),s.summary.text(),s.refPicker==null?"":s.refPicker.value(),s.sourcePicker==null?"":s.sourcePicker.value());}
    static String uri(GitDialogs.State s){return Path.of(URI.create(s.location.workTree())).resolve(s.path.text()).toAbsolutePath().normalize().toUri().toString();}
    private RepositoryLocal.Request prepare(GitDialogs.State s,long token)throws IOException {
        var d=s.local;var stop=(java.util.function.BooleanSupplier)()->closed||nonce!=token;
        switch(d.tool){
            case WORKTREE->{var e=s.sourcePicker==null?d.entry:d.catalog.entries().stream().filter(x->x.directory().equals(s.sourcePicker.value())).findFirst().orElse(null);var r=service.prepareWorktree(new RepositoryWorktrees.Spec(d.catalog,(RepositoryWorktrees.Action)d.action,e,s.path.text().isBlank()?"":uri(s),s.name.text(),s.email.text(),s.summary.text()),stop);if(r instanceof RepositoryWorktrees.PlanReady ready)return ready.plan();throw new IOException(r instanceof RepositoryWorktrees.Failure f?f.message():"Worktree unavailable");}
            case PATCH->{var action=(RepositoryPatchTransfer.Action)d.action;var path=s.summary.text().isBlank()?null:new GitPath(s.summary.text().getBytes(StandardCharsets.UTF_8));var r=service.preparePatchTransfer(new RepositoryPatchTransfer.Spec(d.context,action,uri(s),RepositoryPatchTransfer.Scope.valueOf(s.refPicker.value()),action==RepositoryPatchTransfer.Action.EXPORT_COMMITS?s.name.text():"",action==RepositoryPatchTransfer.Action.EXPORT_COMMITS?s.email.text():"",path),stop);if(r instanceof RepositoryPatchTransfer.PlanReady ready)return ready.plan();throw new IOException(r instanceof RepositoryPatchTransfer.Failure f?f.message():"Patch unavailable");}
            case BISECT->{var r=service.prepareBisect(new RepositoryBisect.Spec(d.context,(RepositoryBisect.Action)d.action,s.name.text(),s.email.text()),stop);if(r instanceof RepositoryBisect.PlanReady ready)return ready.plan();throw new IOException(r instanceof RepositoryBisect.Failure f?f.message():"Bisect unavailable");}
            default->throw new IOException("Not a repository write");
        }
    }
    void action(GitDialogs.Action action){var s=form;if(s==null||ui.gitDialog!=s)return;if(action==GitDialogs.Action.CANCEL){cancel();return;}if(action==GitDialogs.Action.STOP){host.stop(s.operationId);return;}if(action==GitDialogs.Action.DETAILS){host.details(s.operationId);return;}if(s.loading||s.busy)return;
        if(action==GitDialogs.Action.REFRESH){refresh(s);return;}
        if(action==GitDialogs.Action.EXTERNAL&&s.local.plan instanceof RepositoryPatchTransfer.Plan plan){dismiss();host.show(new GitPatchTransferTab(plan,host.copy()));return;}
        if(action!=GitDialogs.Action.APPLY)return;s.error=GitLocalToolsDialog.validation(s);if(!s.error.isEmpty())return;String key=key(s);
        if(s.local.tool==Tool.IGNORE){if(s.local.rule!=null&&s.local.reviewed.equals(key)){var rule=s.local.rule;dismiss();host.editIgnore(rule);return;}s.loading=true;read(s.location,t->{var r=service.prepareIgnore(s.local.context,new GitPath(s.name.text().getBytes(StandardCharsets.UTF_8)),uri(s),()->closed||nonce!=t);if(r instanceof RepositoryIgnore.Ready ready)return ready.rule();throw new IOException(r instanceof RepositoryIgnore.Failure f?f.message():"Ignore rule unavailable");},rule->{if(form==s){s.local.rule=rule;s.local.reviewed=key;s.loading=false;s.focusRequested=true;}});return;}
        if(s.local.plan==null||!s.local.reviewed.equals(key)){s.loading=true;s.local.edited();read(s.location,t->prepare(s,t),plan->{if(form==s){s.local.plan=plan;s.local.reviewed=key;s.loading=false;s.focusRequested=true;}else plan.close();});return;}
        apply(s.local.plan);
    }
    void apply(RepositoryLocal.Request plan){if(!host.writeAvailable())return;String refusal=host.guard(plan);if(!refusal.isEmpty()){MessageRouting.deliver(refusal,form!=null&&ui.gitDialog==form&&host.dialogVisible(form),text->form.error=text,host::error);return;}if(host.dirty(plan)){dismiss();host.confirm(plan);}else if(form!=null)host.write(plan);else host.confirm(plan);}
    void messages(RepositoryPatchTransfer.Plan plan){var tab=new GitFileTab(List.of(plan.label(),plan.commitCount()+" commit messages and patch details"),plan.details().stream().map(v->v+"\n").toList(),"",-1,host.copy()){@Override public String qualifier(){return "Patch messages";}@Override String status(){return UiSymbols.label("Commit series · Ctrl+F Find · Ctrl+C Copy");}};tab.repositoryDirectory=Path.of(URI.create(plan.location().workTree()));host.show(tab);}
    void resume(RepositoryLocal.Request previous){Object intent=host.intent();previous.close();read(previous.location(),t->{var context=fresh(previous.location(),t);if(!context.head().equals(previous.head()))throw new IOException("HEAD changed while saving; Review the action again");RepositoryLocal.Request next;
        if(previous instanceof RepositoryPatchTransfer.Plan p){var spec=p.spec();var r=service.preparePatchTransfer(new RepositoryPatchTransfer.Spec(context,spec.action(),spec.file(),spec.scope(),spec.before(),spec.after(),spec.path()),()->closed||nonce!=t);if(!(r instanceof RepositoryPatchTransfer.PlanReady ready))throw new IOException(r instanceof RepositoryPatchTransfer.Failure f?f.message():"Patch unavailable");next=ready.plan();var n=(RepositoryPatchTransfer.Plan)next;if(!Arrays.equals(p.payload(),n.payload())||!p.beforeId().equals(n.beforeId())||!p.afterId().equals(n.afterId())){next.close();throw new IOException("Patch changed while saving; Review again");}}
        else if(previous instanceof RepositoryBisect.Plan p){var spec=p.spec();var r=service.prepareBisect(new RepositoryBisect.Spec(context,spec.action(),spec.good(),spec.bad()),()->closed||nonce!=t);if(!(r instanceof RepositoryBisect.PlanReady ready))throw new IOException(r instanceof RepositoryBisect.Failure f?f.message():"Bisect unavailable");next=ready.plan();var n=(RepositoryBisect.Plan)next;if(!p.goodId().equals(n.goodId())||!p.badId().equals(n.badId())||!p.state().version().equals(n.state().version()))throw new IOException("Bisect changed while saving; Review again");}
        else throw new IOException("Reopen the worktree action after saving");return next;
    },next->{if(host.sameIntent(intent))host.confirm(next);else next.close();});}
    void started(String id){if(form!=null){form.busy=true;form.operationId=id;form.details=true;form.canStop=ui.gitOperation.canStop();}}
    void finished(RepositoryWrite.Result result){if(form==null)return;boolean visible=ui.gitDialog==form;form.busy=false;form.loading=false;form.local.edited();if(result.succeeded()||!visible){form=null;if(visible){ui.gitDialog=null;host.modal(false);}}else form.error=result.message();}
    private void dismiss(){form=null;ui.gitDialog=null;host.modal(false);}
    void tick(){reads.collect();if(form!=null){if(form.busy)form.canStop=ui.gitOperation.canStop();else if(!host.current(form.location))cancel();}}
    void cancel(){if(form!=null&&form.busy)return;if(form!=null)form.local.edited();++nonce;reads.cancelRead();dismiss();host.invalidate();}
    @Override public void close(){closed=true;++nonce;reads.close(0);if(form!=null&&!form.busy)form.local.edited();}
}
