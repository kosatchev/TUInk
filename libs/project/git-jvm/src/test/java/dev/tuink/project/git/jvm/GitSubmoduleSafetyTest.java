package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositorySubmodules.*;
import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GitSubmoduleSafetyTest {
    @TempDir Path root;
    private GitSubmodulesTest t;
    @BeforeEach void fixture() throws Exception { t=new GitSubmodulesTest();t.root=root;t.setup(); }
    private Path administration(Path child) throws Exception {
        return Path.of(t.f.git(child,"rev-parse","--absolute-git-dir").replaceFirst("\n$",""));
    }
    private Path deinitialize() throws Exception {
        Path admin=administration(t.checkout);t.git("submodule","deinit","--","child space");return admin;
    }
    private void assertUpdated(Plan plan) throws Exception {
        var result=t.write(plan);assertTrue(result.succeeded(),result.message());
        assertEquals(t.next,t.f.git(t.checkout,"rev-parse","HEAD").strip());
        assertEquals("incoming\n",Files.readString(t.checkout.resolve("incoming.txt")));
        assertEquals("",t.f.git(t.checkout,"status","--porcelain"));
        assertTrue(t.f.service.checkWrite(plan,result.token()).succeeded());
    }

    @ParameterizedTest @ValueSource(strings = {"clone", "retained", "initialized"})
    void slowSuccessfulTransfersUseTheWriteBudgetThroughValidationAndPublication(String kind) throws Exception {
        if (!kind.equals("initialized")) {
            Path admin = deinitialize();
            if (kind.equals("clone")) Files.move(admin, root.resolve("retained-administration"));
        }
        t.targetNext();
        Path script = root.resolve("slow-git");
        Files.writeString(script, "#!/bin/sh\nfor arg do\n case \"$arg\" in clone|fetch) sleep 4 ;; esac\ndone\nexec git \"$@\"\n");
        assertTrue(script.toFile().setExecutable(true));
        var process = new GitProcess(script.toString(), t.f.env, 8 * 1024 * 1024, 65536);
        var tool = new GitSubmodules(t.f.service, process, java.time.Duration.ofSeconds(3).toNanos(),
            java.time.Duration.ofMinutes(1).toNanos(), RepositoryNetwork.Authentication.NONE);
        var catalog = tool.catalog(t.f.context(), () -> false);
        var plan = tool.prepare(new Spec(catalog, catalog.entries().getFirst(), Action.UPDATE), () -> false);
        String head = t.git("rev-parse", "HEAD"), index = t.git("ls-files", "--stage");
        var result = tool.write(plan, RepositoryOperation.Monitor.NONE, () -> false);
        assertTrue(result.succeeded(), result.message());
        assertEquals(t.next, t.f.git(t.checkout, "rev-parse", "HEAD").strip());
        assertEquals("incoming\n", Files.readString(t.checkout.resolve("incoming.txt")));
        assertEquals("", t.f.git(t.checkout, "status", "--porcelain"));
        assertEquals(head, t.git("rev-parse", "HEAD")); assertEquals(index, t.git("ls-files", "--stage"));
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void linkedUpdatePreservesTheMainChildAndUsesOnlyItsOwnAdministration(boolean fresh) throws Exception {
        Path mainChild=t.checkout,mainAdmin=administration(mainChild),side=root.resolve("side with space ü");
        t.git("worktree","add","-b","side",side.toString());
        t.f.git(side,"submodule","update","--init","--","child space");
        Path sideChild=side.resolve("child space"),sideAdmin=administration(sideChild);
        assertNotEquals(mainAdmin,sideAdmin);
        t.f.git(side,"submodule","deinit","--","child space");
        if(fresh)Files.move(sideAdmin,root.resolve("retained-side-administration"));
        Files.writeString(mainChild.resolve("file.txt"),"private staged bytes\n");t.f.git(mainChild,"add","file.txt");
        Files.writeString(mainChild.resolve("file.txt"),"private working bytes\n");
        String head=t.f.git(mainChild,"rev-parse","HEAD"),refs=t.f.git(mainChild,"show-ref");
        byte[] index=Files.readAllBytes(mainAdmin.resolve("index")),config=Files.readAllBytes(mainAdmin.resolve("config"));
        t.f.work=side;t.checkout=sideChild;t.targetNext();
        assertUpdated(t.plan(Action.UPDATE));
        assertEquals(head,t.f.git(mainChild,"rev-parse","HEAD"));assertEquals(refs,t.f.git(mainChild,"show-ref"));
        assertArrayEquals(index,Files.readAllBytes(mainAdmin.resolve("index")));assertArrayEquals(config,Files.readAllBytes(mainAdmin.resolve("config")));
        assertEquals("private working bytes\n",Files.readString(mainChild.resolve("file.txt")));
        assertEquals("private staged bytes\n",t.f.git(mainChild,"show",":file.txt"));
        assertNotEquals(mainAdmin,administration(sideChild));if(!fresh)assertEquals(sideAdmin,administration(sideChild));
    }
    @ParameterizedTest @ValueSource(strings={"relative","relative-dot","alias","file-url"})
    void freshCheckoutAndReusedAdministrationKeepNativeUrlResolution(String kind) throws Exception {
        Path admin=deinitialize();Files.move(admin,root.resolve("retained-administration"));
        String url=switch(kind){
            case "relative"->"../child-source";
            case "relative-dot"->"./../child-source";
            case "alias"->{t.git("config","--global","url."+t.child+".insteadOf","fixture:child");yield "fixture:child";}
            default->t.child.toUri().toString();
        };
        t.git("config","submodule.child space.url",url);t.targetNext();assertUpdated(t.plan(Action.UPDATE));
        t.git("commit","-m","PIN UPDATED CHILD");
        // Reuse the original deinitialized store, which has never fetched the next commit.
        Path published=administration(t.checkout);t.git("submodule","deinit","--","child space");
        if(Files.exists(admin))Files.move(admin,root.resolve("fresh-administration"));
        else if(Files.exists(published))Files.move(published,root.resolve("fresh-administration"));
        Files.move(root.resolve("retained-administration"),admin);
        t.git("config","submodule.child space.url",url);assertUpdated(t.plan(Action.UPDATE));
        assertEquals(admin,administration(t.checkout));
    }
    @ParameterizedTest @ValueSource(strings={"refs","index","config","operation","index.lock","pending"})
    void inactiveAdministrationChangesAfterReviewRevokeUpdateBeforeRebinding(String change) throws Exception {
        Path admin=deinitialize();var plan=t.plan(Action.UPDATE);change(admin,change);
        byte[] index=Files.readAllBytes(admin.resolve("index")),head=Files.readAllBytes(admin.resolve("HEAD")),config=Files.readAllBytes(admin.resolve("config"));
        var result=t.write(plan);assertFalse(result.succeeded());assertEquals(RepositoryStage.Outcome.UNCHANGED,result.outcome(),result.message());
        assertFalse(Files.exists(t.checkout.resolve(".git"),LinkOption.NOFOLLOW_LINKS));
        assertArrayEquals(index,Files.readAllBytes(admin.resolve("index")));assertArrayEquals(head,Files.readAllBytes(admin.resolve("HEAD")));assertArrayEquals(config,Files.readAllBytes(admin.resolve("config")));
    }
    @ParameterizedTest @ValueSource(strings={"operation","index.lock","pending","index"})
    void unfinishedInactiveAdministrationRefusesReview(String change) throws Exception {
        Path admin=deinitialize();change(admin,change);var catalog=t.catalog();
        assertInstanceOf(Failure.class,t.f.service.prepareSubmodule(new Spec(catalog,catalog.entries().getFirst(),Action.UPDATE),()->false));
        assertFalse(Files.exists(t.checkout.resolve(".git"),LinkOption.NOFOLLOW_LINKS));
    }
    private void change(Path admin,String change) throws Exception {
        switch(change){
            case "refs"->t.git("--git-dir="+admin,"tag","external");
            case "index"->t.git("--git-dir="+admin,"update-index","--force-remove","--","file.txt");
            case "config"->t.git("--git-dir="+admin,"config","custom.external","changed");
            case "operation"->Files.writeString(admin.resolve("CHERRY_PICK_HEAD"),t.initial+"\n");
            case "index.lock"->Files.writeString(admin.resolve("index.lock"),"foreign lock\n");
            default->{Files.createDirectories(admin.resolve("tuink"));Files.writeString(admin.resolve("tuink/checkout-pending"),"foreign recovery\n");}
        }
    }
    @Test void aSymbolicAdministrationDirectoryCannotRedirectInitialization() throws Exception {
        Path admin=deinitialize(),retained=root.resolve("retained-administration");Files.move(admin,retained);Files.createSymbolicLink(admin,retained);
        var context=t.f.context();assertInstanceOf(Failure.class,t.f.service.submodules(context,()->false));
        assertFalse(Files.exists(t.checkout.resolve(".git"),LinkOption.NOFOLLOW_LINKS));
    }
    @Test void anAdministrationBoundToAnotherWorkingDirectoryCannotBeAttached() throws Exception {
        Path admin=deinitialize();t.git("--git-dir="+admin,"config","core.worktree",t.child.toString());
        var catalog=t.catalog();var result=t.f.service.prepareSubmodule(new Spec(catalog,catalog.entries().getFirst(),Action.UPDATE),()->false);
        assertInstanceOf(Failure.class,result);assertFalse(Files.exists(t.checkout.resolve(".git"),LinkOption.NOFOLLOW_LINKS));
        assertEquals(t.next,t.f.git(t.child,"rev-parse","HEAD").strip());
    }
    @Test void replacingTheRetainedDirectoryAfterReviewCannotPublishTheOldPlan() throws Exception {
        Path admin=deinitialize();var plan=t.plan(Action.UPDATE);Path retained=root.resolve("retained-administration");Files.move(admin,retained);
        try(var files=Files.walk(retained)){
            for(Path file:files.toList())Files.copy(file,admin.resolve(retained.relativize(file)),StandardCopyOption.COPY_ATTRIBUTES);
        }
        var result=t.write(plan);assertFalse(result.succeeded());assertEquals(RepositoryStage.Outcome.UNCHANGED,result.outcome());
        assertFalse(Files.exists(t.checkout.resolve(".git"),LinkOption.NOFOLLOW_LINKS));
    }
    @Test void freshAndReattachedSubmodulesSurviveMovingTheWholeSuperproject() throws Exception {
        Path admin=deinitialize();Files.move(admin,root.resolve("retained-administration"));t.targetNext();assertUpdated(t.plan(Action.UPDATE));
        t.git("commit","-m","PIN UPDATED CHILD");
        for(String folder:List.of("relocated project","relocated again")){
            Path relocated=root.resolve(folder);Files.move(t.f.work,relocated);t.f.work=relocated;t.checkout=relocated.resolve("child space");
            assertEquals(t.next,t.f.git(t.checkout,"rev-parse","HEAD").strip());assertEquals("",t.f.git(t.checkout,"status","--porcelain"));
            t.git("submodule","deinit","--","child space");assertUpdated(t.plan(Action.UPDATE));
        }
    }
    private Path secondChild(String name) throws Exception {
        t.git("config","--file",".gitmodules","submodule."+name+".path","second child");
        t.git("config","--file",".gitmodules","submodule."+name+".url",t.child.toString());
        t.git("update-index","--add","--cacheinfo","160000,"+t.initial+",second child");
        t.git("add",".gitmodules");t.git("commit","-m","SECOND CHILD");return t.f.work.resolve("second child");
    }
    @ParameterizedTest @ValueSource(strings={"refs/nested","objects/nested","tuink/nested"})
    void aSubmoduleNameCannotPublishInsideAnotherChildsGitDirectory(String suffix) throws Exception {
        Path admin=administration(t.checkout);String head=t.f.git(t.checkout,"rev-parse","HEAD");
        byte[] index=Files.readAllBytes(admin.resolve("index")),config=Files.readAllBytes(admin.resolve("config"));
        Path second=secondChild("child space/"+suffix);
        assertInstanceOf(Failure.class,t.f.service.submodules(t.f.context(),()->false));
        assertEquals(head,t.f.git(t.checkout,"rev-parse","HEAD"));assertArrayEquals(index,Files.readAllBytes(admin.resolve("index")));assertArrayEquals(config,Files.readAllBytes(admin.resolve("config")));
        assertFalse(Files.exists(second.resolve(".git"),LinkOption.NOFOLLOW_LINKS));assertFalse(Files.exists(admin.resolve(suffix)));
    }
    @Test void groupedNamesCanPublishUnderOrdinaryAdministrationContainers() throws Exception {
        String name="group/second";Path second=secondChild(name);var catalog=t.catalog();
        var selected=catalog.entries().stream().filter(entry->entry.name().equals(name)).findFirst().orElseThrow();
        var prepared=t.f.service.prepareSubmodule(new Spec(catalog,selected,Action.UPDATE),()->false);
        var result=t.write(assertInstanceOf(Prepared.class,prepared,prepared.toString()).plan());assertTrue(result.succeeded(),result.message());
        assertEquals(t.initial,t.f.git(second,"rev-parse","HEAD").strip());assertTrue(Files.isRegularFile(second.resolve(".git"),LinkOption.NOFOLLOW_LINKS));
        t.git("submodule","deinit","--","second child");assertFalse(Files.exists(second.resolve(".git")));
    }
    @ParameterizedTest @ValueSource(strings={"modules","url"})
    void aParentEditDuringCloneIsKeptAndPreventsPublication(String change) throws Exception {
        Path admin=deinitialize();Files.move(admin,root.resolve("retained-administration"));var plan=t.plan(Action.UPDATE);
        String edited=Files.readString(t.f.work.resolve(".gitmodules"))+"# external edit\n";
        var monitor=new RepositoryOperation.Monitor(){
            @Override public void phase(RepositoryOperation.Phase phase){
                if(phase==RepositoryOperation.Phase.PUBLISHING)try{
                    if(change.equals("modules"))Files.writeString(t.f.work.resolve(".gitmodules"),edited);
                    else t.git("config","submodule.child space.url",root.resolve("external-source").toString());
                }catch(Exception failure){throw new AssertionError(failure);}
            }
        };
        var result=t.f.service.write(plan,monitor,()->false);assertFalse(result.succeeded());
        if(change.equals("modules"))assertEquals(edited,Files.readString(t.f.work.resolve(".gitmodules")));
        else assertEquals(root.resolve("external-source").toString(),t.git("config","--get","submodule.child space.url").strip());
        assertFalse(Files.exists(admin));
        assertFalse(Files.exists(t.checkout.resolve(".git"),LinkOption.NOFOLLOW_LINKS));
    }
}
