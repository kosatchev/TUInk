package dev.tuink.tui;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryStash.*;
import java.io.IOException;
import java.util.*;
import java.util.function.Consumer;

/** Stash drafts and worker reads; writes, dirty decisions and document reconciliation are shared. */
final class GitStashWorkflow implements AutoCloseable {
    record Selected(Catalog catalog, Entry entry) {}
    interface Host extends GitMessageHost {
        RepositorySnapshot repository(); RepositorySnapshot paletteRepository(); boolean current(RepositorySnapshot.Location location); boolean writeAvailable();
        Object intent(); boolean sameIntent(Object intent); Selected selected(); GitPath selectedFile();
        List<GitPath> dirtyPaths(RepositorySnapshot.Location location);
        boolean dirty(Plan plan); void confirm(Plan plan); void write(Plan plan);
        void observed(Catalog catalog); void show(GitTextTab tab); void modal(boolean open);
        void stop(String id); void details(String id); void warning(String text); void invalidate(); Consumer<String> copy();
    }
    private final RepositoryService service;
    private final UiSessionState ui;
    private final Host host;
    private final DocumentIoController reads = new DocumentIoController();
    private volatile long nonce;
    private volatile boolean closed;
    private RepositorySnapshot.Location paletteLocation;
    private final LinkedHashMap<RepositorySnapshot.Location,Catalog> catalogs=new LinkedHashMap<>();
    private GitDialogs.State form;
    private long nextRead;
    GitStashWorkflow(RepositoryService service, UiSessionState ui, Host host) { this.service=service; this.ui=ui; this.host=host; }
    static boolean form(GitDialogs.State state) { return state!=null && state.mode==GitDialogs.Mode.STASH; }
    boolean ready() { return reads.ready(); }
    @FunctionalInterface private interface Job<T> { T run(long token) throws Exception; }
    private <T> void read(RepositorySnapshot.Location location, Job<T> job, Consumer<T> accept) {
        read(location,job,accept,false);
    }
    private <T> void read(RepositorySnapshot.Location location, Job<T> job, Consumer<T> accept, boolean background) {
        long token=++nonce; reads.cancelRead();
        reads.submit(()-> { try { return job.run(token); } finally { host.invalidate(); } }, result -> {
            if (closed || token!=nonce || !host.current(location)) { discard(result.value());return; }
            if (result.succeeded()) accept.accept(result.value());
            else {
                String message=result.failure()==null?"Cannot read Stash":result.failure().getMessage();
                if (!background) MessageRouting.deliver(message,form!=null&&ui.gitDialog==form&&host.dialogVisible(form),text->{form.loading=false;form.error=text;},host::error);
            }
            host.invalidate();
        },GitStashWorkflow::discard); host.invalidate();
    }
    private static void discard(Object value){if(value instanceof RepositoryWrite.Request request)request.close();}
    private Catalog catalog(RepositorySnapshot.Location location,long token) throws IOException {
        var status=service.status(location.workTree(),()->closed||nonce!=token);
        if (!(status instanceof RepositoryService.Ready ready) || !ready.snapshot().location().equals(location)) throw new IOException("Repository context changed");
        var result=service.stashes(new RepositoryBranches.Request(location,ready.snapshot().head()),()->closed||nonce!=token);
        if (result instanceof CatalogReady data) return data.catalog();
        throw new IOException(result instanceof Failure failure?failure.message():"Cannot read Stash");
    }
    private void observe(Catalog catalog) {
        var location=catalog.snapshot().location();catalogs.remove(location);catalogs.put(location,catalog);
        while(catalogs.size()>4)catalogs.remove(catalogs.keySet().iterator().next());
        ui.gitStashes=catalog; host.observed(catalog); nextRead=System.nanoTime()+30_000_000_000L;
    }
    void refresh() { nextRead=0; }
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
        if(System.nanoTime()<nextRead)return;
        nextRead=System.nanoTime()+30_000_000_000L;var captured=paletteLocation;
        read(captured,token->catalog(captured,token),this::observe,true);
    }
    void list() {
        var snapshot=host.repository(); if (snapshot==null) return;
        Object intent=host.intent();
        read(snapshot.location(),token->catalog(snapshot.location(),token),catalog->{
            observe(catalog); if (host.sameIntent(intent)) host.show(new GitStashesTab(catalog,entry->open(new Selected(catalog,entry)),host.copy()));
        });
    }
    void open(Selected selected) {
        if (selected==null) { host.warning("Select a stash in Git Changes or Stashes"); return; }
        Object intent=host.intent(); var captured=selected.catalog().snapshot().location();
        read(captured,token->{
            var result=service.stashView(selected.catalog(),selected.entry(),()->closed||nonce!=token);
            if (result instanceof ViewReady ready) return ready.view();
            throw new IOException(result instanceof Failure failure?failure.message():"Stash is unavailable");
        },view->{ if (host.sameIntent(intent)) host.show(new GitStashTab(view,host.copy())); });
    }
    void operation(Action action) {
        if (!host.writeAvailable()) return;
        operation(action,action==Action.CREATE?null:host.selected());
    }
    void operation(Action action,Selected selected) {
        if (!host.writeAvailable()) return;
        if (action!=Action.CREATE && selected==null) { host.warning("Select a stash in Git Changes or Stashes"); return; }
        var snapshot=selected==null?host.repository():selected.catalog().snapshot(); if (snapshot==null) return;
        form=new GitDialogs.State(GitDialogs.Mode.STASH,snapshot.location()); form.stashAction=action;form.stashRestoreIndex=action==Action.BRANCH;
        form.stashEntry=selected==null?null:selected.entry(); form.stashFile=host.selectedFile();
        form.refPicker=new dev.tuiframe.widget.DropDown<>(List.of(new dev.tuiframe.widget.DropDown.Option<>("All saved changes","All saved changes"),
            new dev.tuiframe.widget.DropDown.Option<>("Selected file","Selected file")),"All saved changes");
        form.branch=snapshot.head().label(); ui.gitDialog=form; host.modal(true); loadForm();
    }
    private void loadForm() {
        var owner=form; if (owner==null) return; owner.loading=true; owner.discardStashPlan(); owner.error="";
        var entry=owner.stashEntry;
        read(owner.location,token->catalog(owner.location,token),catalog->{
            if (form!=owner) return;
            if (entry!=null) {
                var exact=catalog.selected(entry.selector());
                if(entry.equals(exact))owner.stashEntry=exact;
                else {
                    var matches=catalog.entries().stream().filter(e->e.objectId().equals(entry.objectId())).toList();
                    if (matches.size()!=1) { owner.loading=false; owner.error="Selected stash moved, disappeared or is ambiguous; select it again"; return; }
                    owner.stashEntry=matches.getFirst();
                }
            }
            observe(catalog); owner.stashCatalog=catalog; owner.loading=false; owner.branch=catalog.snapshot().head().label(); owner.focusRequested=true;
        });
    }
    private Selection selection(GitDialogs.State owner) {
        var paths=new LinkedHashSet<GitPath>();
        if (owner.stashAction==Action.CREATE) {
            if (owner.refPicker.value().equals("Selected file")) { if (owner.stashFile!=null) paths.add(owner.stashFile); }
            else {
                for (var entry:owner.stashCatalog.snapshot().entries()) { paths.add(entry.path()); if (entry.originalPath()!=null) paths.add(entry.originalPath()); }
                paths.addAll(host.dirtyPaths(owner.location));
            }
        }
        return new Selection(owner.stashCatalog,owner.stashEntry,owner.stashAction,owner.summary.text(),List.copyOf(paths),
            owner.stashUntracked,owner.stashKeepIndex,owner.stashRestoreIndex,owner.name.text(),owner.stashAction==Action.CREATE&&owner.refPicker.value().equals("All saved changes"));
    }
    private Plan prepare(Selection selection,long token) throws IOException {
        var result=service.prepareStash(selection,()->closed||nonce!=token);
        if (result instanceof PlanReady ready) return ready.plan();
        throw new IOException(result instanceof Failure failure?failure.message():"Cannot prepare Stash action");
    }
    void action(GitDialogs.Action action) {
        var owner=form; if (owner==null || ui.gitDialog!=owner) return;
        if (action==GitDialogs.Action.CANCEL) { cancel(); return; }
        if (action==GitDialogs.Action.REFRESH) { loadForm(); return; }
        if (action==GitDialogs.Action.STOP) { host.stop(owner.operationId); return; }
        if (action==GitDialogs.Action.DETAILS) { host.details(owner.operationId); return; }
        if (action!=GitDialogs.Action.APPLY || owner.loading || owner.busy) return;
        if (owner.stashPlan==null) {
            var selection=selection(owner); owner.loading=true; owner.error="";
            read(owner.location,token->prepare(selection,token),plan->{
                if (form!=owner) {plan.close();return;} owner.stashPlan=plan; owner.loading=false; owner.focusRequested=true;
            });
        } else if (host.dirty(owner.stashPlan)) {
            var plan=owner.stashPlan; form=null; ui.gitDialog=null; host.modal(false); host.confirm(plan);
        } else host.write(owner.stashPlan);
    }
    void resume(Plan plan) {
        var captured=plan.selection(); Object intent=host.intent();
        plan.close();
        read(plan.location(),token->{
            var catalog=catalog(plan.location(),token);
            if (!catalog.version().equals(captured.catalog().version())) throw new IOException("Stash list changed while saving; select the entry again");
            // Freeze the reviewed scope: a newly saved copy must never be swept into Include untracked.
            var selection=new Selection(catalog,captured.entry(),captured.action(),captured.message(),
                captured.action()==Action.CREATE?plan.paths():captured.paths(),captured.includeUntracked(),captured.keepIndex(),captured.restoreIndex(),captured.branch());
            return prepare(selection,token);
        },fresh->{ if (host.sameIntent(intent)) host.confirm(fresh);else fresh.close(); });
    }
    void started(String id) { if (form!=null) { form.busy=true; form.operationId=id; form.details=true; form.canStop=ui.gitOperation.canStop(); } }
    void finished(Plan plan,RepositoryWrite.Result result) {
        if (form!=null) {
            boolean visible=ui.gitDialog==form; form.busy=false; form.loading=false; form.discardStashPlan();
            if (result.succeeded() || !visible) { form=null; if (visible) { ui.gitDialog=null; host.modal(false); } }
            else form.error=result.message();
        }
        catalogs.remove(plan.location());
        if(host.current(plan.location()))read(plan.location(),token->catalog(plan.location(),token),catalog->{observe(catalog);refresh();},true);
        else refresh();
    }
    void cancel() {
        if (form!=null && form.busy) return;
        if(form!=null)form.discardStashPlan();
        ++nonce; reads.cancelRead(); form=null; ui.gitDialog=null; host.modal(false); host.invalidate();
    }
    @Override public void close() { closed=true; ++nonce; reads.close(0);if(form!=null&&!form.busy)form.discardStashPlan(); }
}
