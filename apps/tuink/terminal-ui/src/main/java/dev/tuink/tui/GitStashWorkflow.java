package dev.tuink.tui;

import dev.tuink.project.git.*;
import dev.tuink.workbench.git.GitStashActions;
import dev.tuink.workbench.git.GitActionDecision;
import dev.tuink.project.git.RepositoryStash.*;
import java.io.IOException;
import java.util.*;
import java.util.function.Consumer;

/** Stash drafts and worker reads; writes, dirty decisions and document reconciliation are shared. */
final class GitStashWorkflow implements GitDialogWorkflow, AutoCloseable {
    record Selected(Catalog catalog, Entry entry) {}
    interface Host extends GitReadController.Host {
        RepositorySnapshot repository(); RepositorySnapshot paletteRepository(); boolean current(RepositorySnapshot.Location location); boolean writeAvailable();
        Object intent(); boolean sameIntent(Object intent); Selected selected(); GitPath selectedFile();
        List<GitPath> dirtyPaths(RepositorySnapshot.Location location);
        boolean dirty(Plan plan); void confirm(Plan plan); void write(Plan plan);
        void observed(Catalog catalog); void show(GitTextTab tab); void modal(boolean open);
        void stop(String id); void details(String id); void warning(String text); void invalidate(); Consumer<String> copy();
    }
    private final GitStashActions actions;private final dev.tuink.workbench.git.GitPreparation preparation;
    private final UiSessionState ui;
    private final Host host;
    private final GitReadController reads;
    private RepositorySnapshot.Location paletteLocation;
    private final LinkedHashMap<RepositorySnapshot.Location,Catalog> catalogs=new LinkedHashMap<>();
    private GitDialogs.State form;
    private long nextRead;
    GitStashWorkflow(RepositoryService service, UiSessionState ui, Host host) { this.actions=new GitStashActions(service);this.preparation=new dev.tuink.workbench.git.GitPreparation(service); this.ui=ui; this.host=host;this.reads = new GitReadController(ui, host); }
    static boolean form(GitDialogs.State state) { return state!=null && state.mode==GitDialogs.Mode.STASH; }
    boolean ready() { return reads.ready(); }
    private <T> void read(RepositorySnapshot.Location location, GitReadController.Job<T> job, Consumer<T> accept) {
        reads.read(location, form, job, accept);
    }
    private <T> void read(RepositorySnapshot.Location location, GitReadController.Job<T> job, Consumer<T> accept, boolean background) {
        reads.read(location, form, job, accept, background);
    }
    private void observe(Catalog catalog) {
        var location=catalog.snapshot().location();catalogs.remove(location);catalogs.put(location,catalog);
        while(catalogs.size()>4)catalogs.remove(catalogs.keySet().iterator().next());
        ui.gitStashes=catalog; host.observed(catalog); nextRead=System.nanoTime()+30_000_000_000L;
    }
    void refresh() { nextRead=0; }
    long nanosUntilWakeup(long now) {
        if (paletteLocation == null || form != null || reads.busy() || ui.gitWriteBusy) return -1L;
        return nextRead == 0 ? 0L : Math.max(0L, nextRead - now);
    }
    Catalog catalogFor(RepositorySnapshot.Location location) { return catalogs.get(location); }
    void tick() {
        reads.collect();
        if(form!=null) {
            if(form.busy)form.canStop=ui.gitOperation.canStop();
            else if(!host.current(form.location))cancel();
            return;
        }
        if(reads.busy()||ui.gitWriteBusy)return;
        var snapshot=host.paletteRepository();
        if(snapshot==null) {
            if(paletteLocation!=null){paletteLocation=null;host.observed(null);}
            return;
        }
        if(!snapshot.location().equals(paletteLocation)){paletteLocation=snapshot.location();nextRead=0;}
        long now = System.nanoTime();
        if (nanosUntilWakeup(now) != 0L) return;
        nextRead = now + 30_000_000_000L;
        var captured = paletteLocation;
        read(captured,token->actions.catalog(captured,token),this::observe,true);
    }
    void list() {
        var snapshot=host.repository(); if (snapshot==null) return;
        Object intent=host.intent();
        read(snapshot.location(),token->actions.catalog(snapshot.location(),token),catalog->{
            observe(catalog); if (host.sameIntent(intent)) host.show(new GitStashesTab(catalog,entry->open(new Selected(catalog,entry)),host.copy()));
        });
    }
    void open(Selected selected) {
        if (selected==null) { host.warning("Select a stash in Git Changes or Stashes"); return; }
        Object intent=host.intent(); var captured=selected.catalog().snapshot().location();
        read(captured,token->actions.view(selected.catalog(),selected.entry(),token),view->{ if (host.sameIntent(intent)) host.show(new GitStashTab(view,host.copy())); });
    }
    void operation(Action action) {
        if (!host.writeAvailable()) return;
        operation(action,action==Action.CREATE?null:host.selected());
    }
    void operation(Action action,Selected selected) {
        if (!host.writeAvailable()) return;
        if (action!=Action.CREATE && selected==null) { host.warning("Select a stash in Git Changes or Stashes"); return; }
        var snapshot=selected==null?host.repository():selected.catalog().snapshot(); if (snapshot==null) return;
        form=new GitDialogs.State(GitDialogs.Mode.STASH,snapshot.location()); form.stash().action=action;form.stash().restoreIndex=action==Action.BRANCH;
        form.stash().entry=selected==null?null:selected.entry(); form.stash().file=host.selectedFile();
        form.refPicker=new dev.tuiframe.widget.DropDown<>(List.of(new dev.tuiframe.widget.DropDown.Option<>("All saved changes","All saved changes"),
            new dev.tuiframe.widget.DropDown.Option<>("Selected file","Selected file")),"All saved changes");
        form.branch=snapshot.head().label(); ui.gitDialog=form; host.modal(true); loadForm();
    }
    private void loadForm() {
        var owner=form; if (owner==null) return; owner.loading=true; owner.discardStashPlan(); owner.error="";
        var entry=owner.stash().entry;
        read(owner.location,token->actions.catalog(owner.location,token),catalog->{
            if (form!=owner) return;
            try { owner.stash().entry=actions.selected(catalog,entry); }
            catch(IOException invalid) { owner.loading=false;owner.error=invalid.getMessage();return; }
            observe(catalog); owner.stash().catalog=catalog; owner.loading=false; owner.branch=catalog.snapshot().head().label(); owner.focusRequested=true;
        });
    }
    private Selection selection(GitDialogs.State owner) {
        var stash=owner.stash();
        var scope=owner.refPicker.value().equals("Selected file")?GitStashActions.Scope.SELECTED_FILE:GitStashActions.Scope.ALL_SAVED;
        return actions.selection(new GitStashActions.Draft(stash.catalog,stash.entry,stash.action,scope,stash.file,
            stash.message.text(),stash.untracked,stash.keepIndex,stash.restoreIndex,stash.branchName.text()),host.dirtyPaths(owner.location));
    }
    @Override public void action(GitDialogs.Action action) {
        var owner=form; if (owner==null || ui.gitDialog!=owner) return;
        if (action==GitDialogs.Action.CANCEL) { cancel(); return; }
        if (action==GitDialogs.Action.REFRESH) { loadForm(); return; }
        if (action==GitDialogs.Action.STOP) { host.stop(owner.operationId); return; }
        if (action==GitDialogs.Action.DETAILS) { host.details(owner.operationId); return; }
        if (action!=GitDialogs.Action.APPLY || owner.loading || owner.busy) return;
        var selection=selection(owner);
        switch(actions.apply(selection,owner.stash().plan,host::dirty)) {
            case GitActionDecision.Prepare<Plan> ignored -> {
                owner.discardStashPlan();owner.loading=true;owner.error="";
                read(owner.location,token->actions.prepare(selection,token),plan->{
                    if(form!=owner){plan.close();return;}owner.stash().plan=plan;owner.loading=false;owner.focusRequested=true;
                });
            }
            case GitActionDecision.Confirm<Plan> confirm -> {form=null;ui.gitDialog=null;host.modal(false);host.confirm(confirm.plan());}
            case GitActionDecision.Write<Plan> write -> host.write(write.plan());
        }
    }

    void resume(Plan plan) {
        Object intent=host.intent();
        plan.close();
        read(plan.location(),token->preparation.resumeStash(plan,token),fresh->{ if (host.sameIntent(intent)) host.confirm(fresh);else fresh.close(); });
    }
    @Override public void started(String id) { if (form!=null) { form.busy=true; form.operationId=id; form.details=true; form.canStop=ui.gitOperation.canStop(); } }
    void finished(Plan plan,RepositoryWrite.Result result) {
        if (form!=null) {
            boolean visible=ui.gitDialog==form; form.busy=false; form.loading=false; form.discardStashPlan();
            if (result.succeeded() || !visible) { form=null; if (visible) { ui.gitDialog=null; host.modal(false); } }
            else form.error=result.message();
        }
        catalogs.remove(plan.location());
        if(host.current(plan.location()))read(plan.location(),token->actions.catalog(plan.location(),token),catalog->{observe(catalog);refresh();},true);
        else refresh();
    }
    @Override public void cancel() {
        if (form!=null && form.busy) return;
        if(form!=null)form.discardStashPlan();
        reads.cancel(); form=null; ui.gitDialog=null; host.modal(false); host.invalidate();
    }
    @Override public void close() { reads.close();if(form!=null&&!form.busy)form.discardStashPlan(); }
}
