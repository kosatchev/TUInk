package dev.tuink.tui;

import dev.tuink.workbench.concurrent.DocumentIoController;
import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;
class GitWorkflowControllerTest {
    static final RepositorySnapshot.Location A=location("a"),B=location("b");
    static RepositorySnapshot.Location location(String name){return new RepositorySnapshot.Location("file:///"+name+"/","file:///"+name+"/.git/","file:///"+name+"/.git/");}
    static RepositorySnapshot snapshot(RepositorySnapshot.Location location){
        var h=new RepositorySnapshot.Head(RepositorySnapshot.HeadKind.BRANCH,"main","a".repeat(40),"",0,0);
        var e=new RepositorySnapshot.Entry(new GitPath("code.txt".getBytes(java.nio.charset.StandardCharsets.UTF_8)),null,RepositorySnapshot.Change.MODIFIED,RepositorySnapshot.Change.MODIFIED,false,RepositorySnapshot.Submodule.NONE);
        return new RepositorySnapshot(location,h,List.of(e),false);
    }
    static class Service implements RepositoryService {
        String version="one";
        @Override public Result status(String folder,BooleanSupplier cancelled){return new Ready(snapshot(folder.contains("/b/")?B:A));}
        @Override public RepositoryCommit.Result prepareCommit(String folder,BooleanSupplier cancelled){
            return new RepositoryCommit.Ready(new RepositoryCommit.Preview(snapshot(folder.contains("/b/")?B:A),"manifest",version,"Author", ""));
        }
        @Override public RepositoryIdentity.Result identity(String folder,RepositoryIdentity.Scope scope,BooleanSupplier cancelled){
            return new RepositoryIdentity.Ready(new RepositoryIdentity.Snapshot(A,snapshot(A).head(),scope,"Author","author@example.invalid","Author","author@example.invalid","version"));
        }
    }
    static class Host implements GitWorkflowController.Host {
        RepositorySnapshot.Location location=A;boolean dirty=true,modal;int saves;List<RepositoryWrite.Request> writes=new ArrayList<>();
        public RepositorySnapshot repository(){return snapshot(location);}
        public boolean current(RepositorySnapshot.Location location){return location.equals(this.location);}
        public boolean dirty(RepositoryStage.Request request){return dirty;}
        public int dirtyCount(RepositorySnapshot.Location location){return 1;}
        public boolean writeAvailable(){return true;}
        public void write(RepositoryWrite.Request request){writes.add(request);}
        public void saveAndStage(RepositoryStage.Request request){saves++;}
        public void diff(RepositoryComparison.Request request){}
        public void modal(boolean open){modal=open;}
        public void details(String id){}
        public void stop(String id){}
        public void warning(String text){}
        public void invalidate(){}
    }
    @Test void enterInAWriteConfirmationListDoesNotOpenAStagedFileOrStartAWrite() {
        var ui = new UiSessionState(); var host = new Host();
        var confirmation = new GitDialogs.State(GitDialogs.Mode.WRITE, A);
        confirmation.files = new dev.tuiframe.widget.ListView.State(0, 0);
        ui.gitDialog = confirmation;
        try (var flow = new GitWorkflowController(new Service(), ui, host,
            new DocumentIoController(Runnable::run), () -> 0L)) {
            flow.action(GitDialogs.Action.OPEN_FILE);
            assertSame(confirmation, ui.gitDialog);
            assertTrue(host.writes.isEmpty());
        }
    }
    @Test void draftsAreRetainedPerWorktreeAndOnlyAnExplicitValidApplyStartsCommit(){
        var ui=new UiSessionState();var host=new Host();var service=new Service();var time=new AtomicLong();
        try(var flow=new GitWorkflowController(service,ui,host,new DocumentIoController(Runnable::run),time::get)){
            flow.commit();flow.tick();ui.gitDialog.field(GitDialogs.Target.SUMMARY).set("Draft A");ui.gitDialog.description().set("Body\nsecond");flow.cancel();assertTrue(host.writes.isEmpty());
            host.location=B;flow.commit();flow.tick();assertEquals("",ui.gitDialog.field(GitDialogs.Target.SUMMARY).text());ui.gitDialog.field(GitDialogs.Target.SUMMARY).set("Draft B");flow.cancel();
            host.location=A;flow.commit();flow.tick();assertEquals("Draft A",ui.gitDialog.field(GitDialogs.Target.SUMMARY).text());assertEquals("Body\nsecond",ui.gitDialog.description().text());
            flow.action(GitDialogs.Action.APPLY);assertEquals(1,host.writes.size());
            var request=assertInstanceOf(RepositoryCommit.Request.class,host.writes.get(0));assertEquals(A,request.location());assertTrue(request.message().startsWith("Draft A\n\nBody"));
        }
    }
    @Test void aChangedPreviewDisablesApplyUntilExplicitRefreshAndHookFailureRetainsMessage(){
        var ui=new UiSessionState();var host=new Host();var service=new Service();var time=new AtomicLong();
        try(var flow=new GitWorkflowController(service,ui,host,new DocumentIoController(Runnable::run),time::get)){
            flow.commit();flow.tick();ui.gitDialog.field(GitDialogs.Target.SUMMARY).set("Keep draft");service.version="two";time.set(1_000_000_000L);flow.tick();flow.tick();
            assertTrue(ui.gitDialog.stale);flow.action(GitDialogs.Action.APPLY);assertTrue(host.writes.isEmpty());
            flow.action(GitDialogs.Action.REFRESH);flow.tick();assertFalse(ui.gitDialog.stale);assertEquals("Keep draft",ui.gitDialog.field(GitDialogs.Target.SUMMARY).text());
            flow.action(GitDialogs.Action.APPLY);flow.started("op");
            flow.finished(host.writes.get(0),new RepositoryWrite.Result(RepositoryStage.Outcome.UNCHANGED,snapshot(A),"","hook failed","",false,false,List.of()));
            assertEquals("Keep draft",ui.gitDialog.field(GitDialogs.Target.SUMMARY).text());assertTrue(ui.gitDialog.stale);assertEquals("hook failed",ui.gitDialog.error);
        }
    }
    @Test void identityFailureKeepsTheEditedValuesAndErrorUntilExplicitRefresh() {
        var ui = new UiSessionState(); var host = new Host(); var time = new AtomicLong();
        try (var flow = new GitWorkflowController(new Service(), ui, host,
            new DocumentIoController(Runnable::run), time::get)) {
            flow.identity(); flow.tick();
            ui.gitDialog.field(GitDialogs.Target.NAME).set("Edited author"); ui.gitDialog.field(GitDialogs.Target.EMAIL).set("edited@example.invalid");
            flow.action(GitDialogs.Action.APPLY); flow.started("identity-write");
            flow.finished(host.writes.get(0), new RepositoryWrite.Result(RepositoryStage.Outcome.UNCHANGED,
                snapshot(A), "", "Configuration write failed", "", false, false, List.of()));
            flow.tick();
            assertEquals("Edited author", ui.gitDialog.field(GitDialogs.Target.NAME).text());
            assertEquals("edited@example.invalid", ui.gitDialog.field(GitDialogs.Target.EMAIL).text());
            assertEquals("Configuration write failed", ui.gitDialog.error);
        }
    }
    @Test void dirtyStageOffersThreeExplicitOutcomesAndIdentityCancelNeverWrites(){
        var ui=new UiSessionState();var host=new Host();var service=new Service();var time=new AtomicLong();
        var snapshot=snapshot(A);var file=new RepositoryComparison.Request(A,snapshot.head(),snapshot.entries().get(0),RepositoryComparison.Kind.UNSTAGED);
        var request=new RepositoryStage.Request(file,new RepositoryComparison.Version(snapshot.head().objectId(),"index","digest",1));
        try(var flow=new GitWorkflowController(service,ui,host,new DocumentIoController(Runnable::run),time::get)){
            flow.stage(request,false);assertEquals(GitDialogs.Mode.DIRTY,ui.gitDialog.mode);flow.action(GitDialogs.Action.CANCEL);assertTrue(host.writes.isEmpty());
            flow.stage(request,false);flow.action(GitDialogs.Action.STAGE_SAVED);assertEquals(List.of(request),host.writes);assertEquals(0,host.saves);
            flow.stage(request,false);flow.action(GitDialogs.Action.SAVE_AND_STAGE);assertEquals(1,host.saves);assertEquals(1,host.writes.size());
            flow.identity();flow.tick();ui.gitDialog.field(GitDialogs.Target.NAME).set("Cancelled author");flow.cancel();assertEquals(1,host.writes.size());
        }
    }    @Test void oldInspectionCannotPublishAfterAWorktreeOrDialogChange() {
        var ui=new UiSessionState();var shown=new ArrayList<RepositoryInspect.Details>();var intent=new AtomicLong();
        var host=new Host(){
            @Override public void commitDetails(RepositoryInspect.Details details){shown.add(details);}
            @Override public BooleanSupplier inspectionContext(){long captured=intent.get();return ()->intent.get()==captured;}
        };
        var service=new Service(){@Override public RepositoryInspect.DetailsResult details(RepositoryRefs.Target target,BooleanSupplier cancelled){
            var p=new RepositoryInspect.Person("Author","author@example.invalid","2026-01-01T00:00:00Z");
            return new RepositoryInspect.DetailsReady(new RepositoryInspect.Details(target,"b".repeat(40),List.of(),p,p,"message",List.of(),"Unsigned"));
        }};
        var tasks=new ArrayList<Runnable>();
        try(var flow=new GitWorkflowController(service,ui,host,new DocumentIoController(tasks::add),()->0L)) {
            var a=snapshot(A);flow.details(new RepositoryRefs.Target(A,a.head(),"",a.head().objectId(),a.head().objectId()));
            host.location=B;tasks.removeFirst().run();flow.tick();assertTrue(shown.isEmpty());
            var b=snapshot(B);flow.details(new RepositoryRefs.Target(B,b.head(),"",b.head().objectId(),b.head().objectId()));
            flow.filters(RepositoryHistory.Filters.NONE,ignored->{});tasks.removeFirst().run();flow.tick();assertTrue(shown.isEmpty());assertEquals(GitDialogs.Mode.FILTERS,ui.gitDialog.mode);
            flow.cancel();flow.details(new RepositoryRefs.Target(B,b.head(),"",b.head().objectId(),b.head().objectId()));
            intent.incrementAndGet();tasks.removeFirst().run();flow.tick();assertTrue(shown.isEmpty());
        }
    }

}
