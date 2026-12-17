package dev.tuink.tui;
import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import dev.tuiframe.cell.*;
import dev.tuiframe.geometry.*;
import dev.tuiframe.input.*;
import dev.tuiframe.style.CellStyle;
import java.util.*;
import org.junit.jupiter.api.Test;
class GitDialogsTest {
    static final RepositorySnapshot.Location LOCATION=new RepositorySnapshot.Location("file:///repo/","file:///repo/.git/","file:///repo/.git/");
    static final RepositorySnapshot.Head HEAD=new RepositorySnapshot.Head(RepositorySnapshot.HeadKind.BRANCH,"main","a".repeat(40),"",0,0);
    static GitDialogs.State commit(){
        var s=new GitDialogs.State(GitDialogs.Mode.COMMIT,LOCATION);s.branch="main";
        var e=new RepositorySnapshot.Entry(new GitPath("code.txt".getBytes(java.nio.charset.StandardCharsets.UTF_8)),null,RepositorySnapshot.Change.MODIFIED,RepositorySnapshot.Change.NONE,false,RepositorySnapshot.Submodule.NONE);
        s.commit().preview=new RepositoryCommit.Preview(new RepositorySnapshot(LOCATION,HEAD,List.of(e),false),"manifest","version","Author","");return s;
    }
    private final Rect viewport=new Rect(0,0,90,30);
    private void focus(GitDialogs.State s,GitDialogs.Target t){var p=GitDialogs.place(s,viewport);s.focus.focus(p.scope(),t);}
    private GitDialogs.Action enter(GitDialogs.State s){return GitDialogs.place(s,viewport).handle(KeyStroke.of(KeyStroke.Key.ENTER),null,this);}
    @Test void onlyRepairingEachRejectedFieldEnablesCommit() {
        var s = commit();
        s.field(GitDialogs.Target.SUMMARY).set("old subject");
        s.description().set("old body");
        var original = GitDialogs.place(s, viewport);
        original.handle(new PasteEvent("partial", true), null, this);
        original.handle(KeyStroke.of(KeyStroke.Key.HOME), null, this);
        assertFalse(s.validation().isEmpty());
        assertEquals("old subject", s.field(GitDialogs.Target.SUMMARY).text());
        focus(s, GitDialogs.Target.DESCRIPTION);
        GitDialogs.place(s, viewport).handle(new PasteEvent("x".repeat(65537), false), null, this);
        assertEquals("old body", s.description().text());
        focus(s, GitDialogs.Target.SUMMARY);
        GitDialogs.place(s, viewport).handle(new TextInput("new "), null, this);
        assertFalse(s.validation().isEmpty());
        assertFalse(GitDialogs.place(s, viewport).scope().target(GitDialogs.Target.APPLY).orElseThrow().enabled());
        focus(s, GitDialogs.Target.DESCRIPTION);
        GitDialogs.place(s, viewport).handle(new TextInput("!"), null, this);
        assertEquals("", s.validation());
        focus(s, GitDialogs.Target.APPLY);
        assertEquals(GitDialogs.Action.APPLY, enter(s));
    }

    @Test void truncatedPasteOnTheCommitButtonCannotBecomeAConfirmation() {
        var state = commit();
        state.field(GitDialogs.Target.SUMMARY).set("subject");
        focus(state, GitDialogs.Target.APPLY);
        assertEquals(GitDialogs.Action.NONE,
            GitDialogs.place(state, viewport).handle(new PasteEvent("partial", true), null, this));
        assertEquals(GitDialogs.Action.APPLY, enter(state));
    }

    @Test void summaryAndMultilineDescriptionHaveIndependentFocusAndEnterDoesNotCommit(){
        var s=commit();GitDialogs.place(s,viewport).handle(new TextInput("Subject"),null,this);
        assertEquals("Subject",s.field(GitDialogs.Target.SUMMARY).text());
        GitDialogs.place(s,viewport).handle(KeyStroke.of(KeyStroke.Key.TAB),null,this);
        assertTrue(s.descriptionFocused());enter(s);GitDialogs.place(s,viewport).handle(new TextInput("Body"),null,this);
        assertEquals("\nBody",s.description().text());
        assertEquals(GitDialogs.Action.NONE,enter(s));assertEquals("\nBody\n",s.description().text());
        focus(s,GitDialogs.Target.APPLY);assertEquals(GitDialogs.Action.APPLY,enter(s));
    }
    @Test void staleOrEmptyIndexDisablesCommitAndPreservesDraftAcrossResize(){
        var s=commit();s.field(GitDialogs.Target.SUMMARY).set("Keep this draft");s.description().set("Body\nsecond");s.stale=true;
        var p=GitDialogs.place(s,new Rect(0,0,38,12));assertNull(p.compact());
        assertFalse(p.scope().target(GitDialogs.Target.APPLY).orElseThrow().enabled());
        var cells=new CellBuffer(12,38);p.paint(new Canvas(cells),role->CellStyle.DEFAULT);
        for(int width:new int[]{1,16,30})for(int height:new int[]{2,6,10}){
            var small=GitDialogs.place(s,new Rect(0,0,width,height));assertNotNull(small.compact());small.paint(new Canvas(new CellBuffer(height,width)),role->CellStyle.DEFAULT);
            assertEquals(GitDialogs.Action.CANCEL,small.handle(KeyStroke.of(KeyStroke.Key.ESCAPE),null,this));
        }
        assertEquals("Keep this draft",s.field(GitDialogs.Target.SUMMARY).text());assertEquals("Body\nsecond",s.description().text());
    }
    @Test void fixupFooterMeasuresTheLongLabelAndWrapsOnlyWhenNeeded() {
        var state = commit();
        state.commit().mode = RepositoryCommit.Mode.FIXUP;
        for (int width : new int[]{34, 37, 90}) {
            var placed = GitDialogs.place(state, new Rect(0, 0, width, 24));
            var apply = buttonBounds(placed, GitDialogs.Target.APPLY);
            var refresh = buttonBounds(placed, GitDialogs.Target.REFRESH);
            var cancel = buttonBounds(placed, GitDialogs.Target.CANCEL);
            assertEquals(apply.rightExclusive() + 2, cancel.x());
            assertEquals(apply.y(), cancel.y());
            assertEquals(placed.bounds().x() + 1, refresh.x());
            assertTrue(placed.scope().tabOrder().indexOf(GitDialogs.Target.APPLY)
                < placed.scope().tabOrder().indexOf(GitDialogs.Target.REFRESH),
                "Tab after the form fields must reach Apply before Refresh");
            assertEquals(width < 37 ? refresh.y() + 1 : refresh.y(), cancel.y());
            assertEquals(placed.bounds().rightExclusive() - 1, cancel.rightExclusive());
            assertEquals(placed.bounds().bottomExclusive() - 1, cancel.y());
            assertEquals(GitDialogs.Action.REFRESH, click(placed, refresh));
            assertEquals(GitDialogs.Action.CANCEL, click(placed, cancel));
        }
    }

    @Test void narrowBusyFooterKeepsDetailsAndStopWithinTheDialog() {
        var state = commit();
        state.commit().mode = RepositoryCommit.Mode.FIXUP;
        state.busy = true;
        state.details = true;
        state.canStop = true;
        var placed = GitDialogs.place(state, new Rect(0, 0, 34, 24));
        var details = buttonBounds(placed, GitDialogs.Target.DETAILS);
        var stop = buttonBounds(placed, GitDialogs.Target.STOP);
        var cancel = buttonBounds(placed, GitDialogs.Target.CANCEL);
        assertEquals(details.y(), stop.y());
        assertEquals(stop.y() + 1, cancel.y());
        assertEquals(placed.bounds().bottomExclusive() - 1, cancel.y());
        assertTrue(details.rightExclusive() < stop.x());
        assertTrue(stop.bottomExclusive() <= cancel.y());
        assertEquals(GitDialogs.Action.DETAILS, click(placed, details));
        assertEquals(GitDialogs.Action.STOP, click(placed, stop));
        assertEquals(GitDialogs.Action.NONE, click(placed, cancel));
    }

    private static Rect buttonBounds(GitDialogs.Placement placed, GitDialogs.Target target) {
        return placed.scope().target(target).orElseThrow().placement().bounds();
    }

    private GitDialogs.Action click(GitDialogs.Placement placed, Rect bounds) {
        return placed.handle(new PointerEvent(bounds.y(), bounds.x() + 1, PointerEvent.Kind.PRESS,
            PointerEvent.Button.LEFT, Set.of()), null, this);
    }

    @Test void stagedFileEnterReturnsAnOpenIntentAndIdentityRequiresBothValidValues(){
        var s=commit();focus(s,GitDialogs.Target.FILES);assertEquals(GitDialogs.Action.OPEN_FILE,enter(s));assertEquals("code.txt",s.selectedFile().path().label());
        var identity=new GitDialogs.State(GitDialogs.Mode.IDENTITY,LOCATION);
        identity.identity().snapshot=new RepositoryIdentity.Snapshot(LOCATION,HEAD,RepositoryIdentity.Scope.REPOSITORY,"","","","","version");
        identity.field(GitDialogs.Target.NAME).set("Author");identity.field(GitDialogs.Target.EMAIL).set("invalid");
        assertFalse(GitDialogs.place(identity,viewport).scope().target(GitDialogs.Target.APPLY).orElseThrow().enabled());
        identity.field(GitDialogs.Target.EMAIL).set("author@example.invalid");assertTrue(GitDialogs.place(identity,viewport).scope().target(GitDialogs.Target.APPLY).orElseThrow().enabled());
        focus(identity,GitDialogs.Target.APPLY);assertEquals(GitDialogs.Action.APPLY,enter(identity));
    }
    @Test void tagAnnotationAndDirtyDecisionUseTheSharedCompactFallbackBeforeControlsOverlap() {
        var tag=new GitDialogs.State(GitDialogs.Mode.REFS,LOCATION);tag.refs().action=RepositoryRefs.Action.CREATE_TAG;
        var small=GitDialogs.place(tag,new Rect(0,0,38,12));assertNotNull(small.compact());
        small.paint(new Canvas(new CellBuffer(12,38)),role->CellStyle.DEFAULT);
        assertEquals(GitDialogs.Action.CANCEL,small.handle(KeyStroke.of(KeyStroke.Key.ESCAPE),null,this));
        var dirty=new GitDialogs.State(GitDialogs.Mode.REF_DIRTY,LOCATION);
        assertNotNull(GitDialogs.place(dirty,new Rect(0,0,38,12)).compact());
    }
    @Test void enablingForceDeleteDoesNotReplayADisabledInitialFocusRequest() {
        var s=new GitDialogs.State(GitDialogs.Mode.REFS,LOCATION);s.refs().action=RepositoryRefs.Action.DELETE_BRANCH;
        s.refs().preview=new RepositoryRefs.Preview(new RepositoryRefs.Target(LOCATION,HEAD,"refs/heads/topic","b".repeat(40),"b".repeat(40)),"","",false,"config","","","index");
        var p=GitDialogs.place(s,viewport);assertEquals(GitDialogs.Target.CANCEL,s.focus.focused().orElseThrow());
        p.handle(KeyStroke.of(KeyStroke.Key.TAB,KeyStroke.Modifier.SHIFT),null,this);
        GitDialogs.place(s,viewport).handle(new TextInput(" "),null,this);assertTrue(s.refs().force);
        assertEquals(GitDialogs.Target.FORCE,s.focus.focused().orElseThrow());
        GitDialogs.place(s,viewport).handle(KeyStroke.of(KeyStroke.Key.TAB),null,this);
        assertEquals(GitDialogs.Target.APPLY,s.focus.focused().orElseThrow());assertEquals(GitDialogs.Action.APPLY,enter(s));
    }
    @Test void longOperationReviewScrollsInsideTheDialogAndNeverDisplacesItsActions() {
        for(var mode:List.of(GitDialogs.Mode.WRITE,GitDialogs.Mode.WRITE_DIRTY)) {
            var s=new GitDialogs.State(mode,LOCATION);s.write().request=new RepositoryCommit.Request(commit().commit().preview,"Reviewed message\n");
            s.write().confirmation=java.util.stream.IntStream.range(0,100).mapToObj(i->"Operation detail "+i).toList();
            var p=GitDialogs.place(s,viewport);
            for(var target:p.scope().targets()) {
                var bounds=target.placement().bounds();assertTrue(bounds.y()>p.bounds().y());assertTrue(bounds.bottomExclusive()<=p.bounds().bottomExclusive(),target.id().toString());
            }
            focus(s,GitDialogs.Target.FILES);p=GitDialogs.place(s,viewport);p.handle(KeyStroke.of(KeyStroke.Key.END),null,this);
            assertNotEquals(dev.tuiframe.widget.ListView.State.initial(),s.files);
            focus(s,mode==GitDialogs.Mode.WRITE?GitDialogs.Target.APPLY:GitDialogs.Target.SAVE_COPY);
            assertEquals(mode==GitDialogs.Mode.WRITE?GitDialogs.Action.APPLY:GitDialogs.Action.COPY_REF,enter(s));
        }
    }
    @Test void stashActionsKeepTheirControlsInsideTheSmallestUsableDialog() {
        for(var action:RepositoryStash.Action.values()) {
            var s=new GitDialogs.State(GitDialogs.Mode.STASH,LOCATION);s.stash().action=action;
            s.stash().catalog=new RepositoryStash.Catalog(new RepositorySnapshot(LOCATION,HEAD,List.of(),false),List.of(),"list",false);
            if(action!=RepositoryStash.Action.CREATE)s.stash().entry=new RepositoryStash.Entry("stash@{0}","b".repeat(40),1,"On main: saved work","main");
            s.refPicker=new dev.tuiframe.widget.DropDown<>(List.of(new dev.tuiframe.widget.DropDown.Option<>("All saved changes","All saved changes")),"All saved changes");s.field(GitDialogs.Target.NAME).set("restored");
            var p=GitDialogs.place(s,new Rect(0,0,38,17));assertNull(p.compact());
            for(var target:p.scope().targets()){var b=target.placement().bounds();assertTrue(b.y()>p.bounds().y());assertTrue(b.bottomExclusive()<=p.bounds().bottomExclusive(),action+" "+target.id());assertTrue(b.rightExclusive()<p.bounds().rightExclusive(),action+" "+target.id());}
            p.paint(new Canvas(new CellBuffer(17,38)),role->CellStyle.DEFAULT);
            var compact=GitDialogs.place(s,new Rect(0,0,24,8));assertNotNull(compact.compact());assertEquals(GitDialogs.Action.CANCEL,compact.handle(KeyStroke.of(KeyStroke.Key.ESCAPE),null,this));
        }
    }
    @Test void replayControlsAndMessagesStayInsideTheDialogAndCompactResizeKeepsThePlan() {
        var snapshot=new RepositorySnapshot(LOCATION,HEAD,List.of(),false);
        var before=new RepositoryMerge.State(snapshot,RepositoryMerge.Kind.NONE,"state","metadata","index",List.of(),"",HEAD.objectId(),"refs/heads/main","",List.of(),List.of());
        for(var mode:RepositoryRewrite.Mode.values()) {
            var s=new GitDialogs.State(GitDialogs.Mode.REWRITE,LOCATION);s.rewrite().mode=mode;s.rewrite().context=new RepositoryBranches.Request(LOCATION,HEAD);s.field(GitDialogs.Target.NAME).set(mode.rebase()?"main":"b".repeat(40));
            var commits=List.of(new RepositoryRewrite.Commit("b".repeat(40),List.of(HEAD.objectId()),"ONE\n"),new RepositoryRewrite.Commit("c".repeat(40),List.of("b".repeat(40)),"TWO\n"));
            var spec=new RepositoryRewrite.Spec(s.rewrite().context,mode,mode.rebase()?"":"b".repeat(40),mode.rebase()?"main":"","",0,false);
            var draft=new RepositoryRewrite.Draft(spec,before,mode.rebase()?"":"b".repeat(40),mode.rebase()?HEAD.objectId():"",mode.rebase()?HEAD.objectId():"",mode==RepositoryRewrite.Mode.INTERACTIVE?commits:commits.subList(0,1),List.of(),"history");GitRewriteDialog.seed(s,draft,false);
            var p=GitDialogs.place(s,new Rect(0,0,38,20));assertNull(p.compact());for(var target:p.scope().targets()){var b=target.placement().bounds();assertTrue(b.y()>p.bounds().y(),target.id().toString());assertTrue(b.bottomExclusive()<=p.bounds().bottomExclusive(),target.id().toString());assertTrue(b.rightExclusive()<p.bounds().rightExclusive(),target.id().toString());}p.paint(new Canvas(new CellBuffer(20,38)),role->CellStyle.DEFAULT);
            var retained=s.rewrite().steps;var small=GitDialogs.place(s,new Rect(0,0,24,8));assertNotNull(small.compact());small.paint(new Canvas(new CellBuffer(8,24)),role->CellStyle.DEFAULT);assertEquals(retained,s.rewrite().steps);assertEquals(GitDialogs.Action.CANCEL,small.handle(KeyStroke.of(KeyStroke.Key.ESCAPE),null,this));
        }
    }
}
