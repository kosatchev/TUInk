package dev.tuink.project.git.jvm;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryNetwork.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class GitNetworkTest {
    @TempDir Path root;
    Path bare,work,other,home;
    GitCliRepositoryService service;
    Map<String,String> env;
    @BeforeEach void fixture()throws Exception {
        home=Files.createDirectory(root.resolve("home"));bare=root.resolve("server.git");work=root.resolve("work");other=root.resolve("other");
        env=new HashMap<>(System.getenv());env.keySet().removeIf(n->n.startsWith("GIT_"));env.put("HOME",home.toString());env.put("XDG_CONFIG_HOME",home.resolve(".config").toString());env.put("GIT_CONFIG_NOSYSTEM","1");
        git(root,"init","--bare","--initial-branch=main",bare.toString());git(root,"init","--initial-branch=main",work.toString());
        Files.writeString(work.resolve("file.txt"),"base\n");git(work,"add",".");git(work,"commit","-m","BASE");git(work,"remote","add","origin",bare.toString());git(work,"push","-u","origin","main");git(root,"clone",bare.toString(),other.toString());
        service=new GitCliRepositoryService("git",env,Duration.ofSeconds(15),8*1024*1024,65536,5000);
    }
    RepositorySnapshot state(){return assertInstanceOf(RepositoryService.Ready.class,service.status(work.toUri().toString(),()->false)).snapshot();}
    RepositoryBranches.Request context(){var s=state();return new RepositoryBranches.Request(s.location(),s.head());}
    Catalog catalog(){return assertInstanceOf(CatalogReady.class,service.remotes(context(),()->false)).catalog();}
    Selection selection(Action action,String source,String dest,boolean upstream,List<String> tags){return new Selection(catalog(),action,"origin",source,dest,upstream,tags);}
    Plan plan(Action action){return plan(selection(action,"main","main",false,List.of()));}
    Plan plan(Selection selection){var result=service.prepareNetwork(selection,Authentication.NONE,()->false);return assertInstanceOf(PlanReady.class,result,result.toString()).plan();}
    RepositoryWrite.Result write(RepositoryWrite.Request request){return service.networkWrite(request,Authentication.NONE,RepositoryOperation.Monitor.NONE,()->false);}
    String head(Path repo)throws Exception{return git(repo,"rev-parse","HEAD").strip();}
    void serverCommit(String name,String content)throws Exception {Files.writeString(other.resolve(name),content);git(other,"add",".");git(other,"commit","-m","SERVER "+name);git(other,"push","origin","main");}
    @Test void remotesKeepScopesAndDifferentFetchPushUrlsAndOnlyChangeSelectedLocalConfig()throws Exception {
        git(work,"remote","add","second",root.resolve("second.git").toString());git(work,"remote","set-url","--push","origin",root.resolve("push.git").toString());
        var before=catalog();var origin=before.remote("origin");assertTrue(origin.local());assertEquals(List.of(bare.toString()),origin.fetchUrls());assertNotEquals(origin.fetchUrls(),origin.pushUrls());String second=git(work,"config","--get-regexp","remote.second");
        var edit=write(new Change(before,ConfigAction.EDIT,"origin",bare.toString(),bare.toString()));assertTrue(edit.succeeded(),edit.message());assertEquals(bare.toString(),git(work,"remote","get-url","--push","origin").strip());
        assertTrue(write(new Change(catalog(),ConfigAction.REMOVE,"origin","","")).succeeded());assertEquals(second,git(work,"config","--get-regexp","remote.second"));assertTrue(git(work,"show-ref").contains("refs/heads/main"));
        assertTrue(write(new Change(catalog(),ConfigAction.ADD,"added",bare.toString(),"")).succeeded());assertEquals(bare.toString(),git(work,"remote","get-url","added").strip());
    }
    @Test void dottedRemoteSubsectionsStayIndependentThroughEditRemoveAndResultChecks() throws Exception {
        for (String name : List.of("origin.backup", "origin.backup.deep", "Origin.Team/mirror.dot"))
            git(work, "remote", "add", name, bare.toString());
        git(work, "config", "remote.origin.backup.extra", "kept");
        var edited = new Change(catalog(), ConfigAction.EDIT, "origin", other.toString(), bare.toString());
        var result = write(edited); assertTrue(result.succeeded(), result.message());
        assertTrue(service.checkNetwork(edited, result.token(), Authentication.NONE).succeeded());
        assertEquals(List.of(bare.toString()), catalog().remote("origin.backup").fetchUrls());
        for (String name : List.of("origin", "origin.backup")) {
            var removed = new Change(catalog(), ConfigAction.REMOVE, name, "", "");
            result = write(removed); assertTrue(result.succeeded(), result.message());
            assertTrue(service.checkNetwork(removed, result.token(), Authentication.NONE).succeeded());
            assertNull(catalog().remote(name));
            assertTrue(catalog().remote("origin.backup.deep").local());
            assertTrue(catalog().remote("Origin.Team/mirror.dot").local());
        }
        result = write(new Change(catalog(), ConfigAction.ADD, "origin", bare.toString(), ""));
        assertTrue(result.succeeded(), result.message()); assertTrue(catalog().remote("origin").local());
    }
    @Test void aLocalDottedRemoteCannotAuthorizeChangesOrTransportForAnInheritedParent() throws Exception {
        git(work, "remote", "remove", "origin");
        git(work, "remote", "add", "origin.backup", bare.toString());
        git(work, "config", "--file", home.resolve(".gitconfig").toString(), "remote.origin.url", bare.toString());
        var before = catalog(); assertFalse(before.remote("origin").local()); assertTrue(before.remote("origin.backup").local());
        byte[] original = Files.readAllBytes(work.resolve(".git/config"));
        assertFalse(write(new Change(before, ConfigAction.EDIT, "origin", other.toString(), "")).succeeded());
        assertFalse(write(new Change(before, ConfigAction.REMOVE, "origin", "", "")).succeeded());
        assertInstanceOf(Failure.class, service.prepareNetwork(new Selection(before, Action.FETCH, "origin", "", "", false, List.of()), Authentication.NONE, () -> false));
        assertArrayEquals(original, Files.readAllBytes(work.resolve(".git/config")));
    }
    @Test void movingIdenticalRemoteValuesToAnotherScopeInvalidatesTheCapturedCatalog() throws Exception {
        var before = catalog();
        Path global = home.resolve(".gitconfig");
        git(work, "config", "--file", global.toString(), "remote.origin.url", bare.toString());
        git(work, "config", "--file", global.toString(), "remote.origin.fetch", "+refs/heads/*:refs/remotes/origin/*");
        git(work, "config", "--local", "--remove-section", "remote.origin");
        var after = catalog(); assertEquals(before.remote("origin").fetchUrls(), after.remote("origin").fetchUrls());
        assertFalse(after.remote("origin").local()); assertNotEquals(before.version(), after.version());
        assertFalse(write(new Change(before, ConfigAction.EDIT, "origin", other.toString(), "")).succeeded());
    }
    @Test void remoteConfigurationReceiptsCompareRawValuesAcrossFetchAndPushUrlRewrites()throws Exception {
        String fetch=root.resolve("fetch").toString()+"/",push=root.resolve("push").toString()+"/";
        git(work,"config","--local","url."+fetch+".insteadOf","lab:");
        git(work,"config","--local","url."+push+".pushInsteadOf","lab:");
        var added=new Change(catalog(),ConfigAction.ADD,"Alias.One","lab:repo.git","");
        var result=write(added);assertTrue(result.succeeded(),result.message());assertEquals(RepositoryStage.Outcome.APPLIED,result.outcome());
        assertEquals("lab:repo.git",git(work,"config","--local","remote.Alias.One.url").strip());
        assertEquals(List.of(fetch+"repo.git"),catalog().remote("Alias.One").fetchUrls());
        assertEquals(List.of(push+"repo.git"),catalog().remote("Alias.One").pushUrls());
        assertTrue(service.checkNetwork(added,result.token(),Authentication.NONE).succeeded());
        var edited=new Change(catalog(),ConfigAction.EDIT,"Alias.One","lab:next.git","lab:upload.git");
        result=write(edited);assertTrue(result.succeeded(),result.message());
        assertEquals("lab:upload.git",git(work,"config","--local","remote.Alias.One.pushurl").strip());
        assertTrue(service.checkNetwork(edited,result.token(),Authentication.NONE).succeeded());
        // The same effective URL does not authorize a different persisted setting.
        git(work,"config","--local","remote.Alias.One.url",fetch+"next.git");
        assertEquals(fetch+"next.git",git(work,"remote","get-url","Alias.One").strip());
        assertFalse(service.checkNetwork(edited,result.token(),Authentication.NONE).succeeded());
    }
    @Test void staleConfigurationAndInvalidSecretUrlsNeverPublish()throws Exception {
        var old=catalog();git(work,"config","remote.origin.url",root.resolve("moved.git").toString());String config=Files.readString(work.resolve(".git/config"));
        assertFalse(write(new Change(old,ConfigAction.EDIT,"origin",bare.toString(),"")).succeeded());assertEquals(config,Files.readString(work.resolve(".git/config")));
        assertFalse(write(new Change(catalog(),ConfigAction.ADD,"bad..name",bare.toString(),"")).succeeded());
        assertFalse(write(new Change(catalog(),ConfigAction.ADD,"unsafe","https://user:private-test-secret@example.invalid/repo","")).succeeded());assertFalse(Files.readString(work.resolve(".git/config")).contains("private-test-secret"));
        git(work,"config","remote.origin.url","https://user:private-test-secret@example.invalid/repo?token=another-private-test-secret");String shown=catalog().toString();assertFalse(shown.contains("private-test-secret"));assertFalse(shown.contains("another-private-test-secret"));
    }
    @Test void configuredGlobalRemoteIsVisibleButCannotBeRemovedAsALocalSetting()throws Exception {
        git(work,"config","--global","remote.inherited.url",bare.toString());var c=catalog();assertFalse(c.remote("inherited").local());String config=Files.readString(home.resolve(".gitconfig"));
        assertFalse(write(new Change(c,ConfigAction.REMOVE,"inherited","","")).succeeded());assertEquals(config,Files.readString(home.resolve(".gitconfig")));
    }
    @Test void fetchMovesOnlyTrackingRefsAndUpdatesCountersAndFetchTime()throws Exception {
        String before=head(work);Files.writeString(work.resolve("staged.txt"),"staged\n");git(work,"add","staged.txt");Files.writeString(work.resolve("file.txt"),"working\n");byte[] index=Files.readAllBytes(work.resolve(".git/index"));
        serverCommit("server.txt","server\n");var result=write(plan(Action.FETCH));assertTrue(result.succeeded(),result.message());assertEquals(before,head(work));assertEquals(head(other),git(work,"rev-parse","origin/main").strip());assertEquals(1,state().head().behind());assertArrayEquals(index,Files.readAllBytes(work.resolve(".git/index")));assertEquals("working\n",Files.readString(work.resolve("file.txt")));assertNotNull(catalog().remote("origin").fetchedAt());
    }
    @Test void fetchAllReportsPartialResultsPerRemote()throws Exception {
        git(work,"remote","add","missing",root.resolve("absent.git").toString());serverCommit("server.txt","server\n");var result=write(plan(new Selection(catalog(),Action.FETCH_ALL,"","","",false,List.of())));
        assertFalse(result.succeeded());assertEquals(2,result.items().size());assertTrue(result.items().stream().anyMatch(i->i.target().equals("origin")&&i.outcome()==RepositoryStage.Outcome.APPLIED));assertEquals(head(other),git(work,"rev-parse","origin/main").strip());
    }
    @Test void normalPushUsesTheCommitOidAndSetsTheShownUpstreamWithoutSendingStagedText()throws Exception {
        Files.writeString(work.resolve("committed.txt"),"committed\n");git(work,"add",".");git(work,"commit","-m","OUTGOING");String expected=head(work);Files.writeString(work.resolve("staged.txt"),"not committed\n");git(work,"add","staged.txt");
        var request=plan(selection(Action.PUSH,"main","published",true,List.of()));assertTrue(request.commits().stream().anyMatch(s->s.contains("OUTGOING")));var result=write(request);assertTrue(result.succeeded(),result.message());
        assertEquals(expected,git(bare,"rev-parse","refs/heads/published").strip());assertEquals("origin",git(work,"config","branch.main.remote").strip());assertEquals("refs/heads/published",git(work,"config","branch.main.merge").strip());assertEquals("staged.txt",git(work,"diff","--cached","--name-only").strip());
        assertEquals("",git(bare,"ls-tree","refs/heads/published","staged.txt"));
    }
    @Test void pushChecksTheSeparatePushUrlAndLeavesTheFetchServerUntouched()throws Exception {
        Path destination=root.resolve("push-server.git");git(root,"clone","--bare",bare.toString(),destination.toString());git(work,"config","remote.origin.pushurl",destination.toString());String old=head(bare);
        Files.writeString(work.resolve("push-only.txt"),"push only\n");git(work,"add",".");git(work,"commit","-m","PUSH ONLY");var request=plan(Action.PUSH);assertEquals(destination.toString(),request.destination());var result=write(request);assertTrue(result.succeeded(),result.message());assertEquals(head(work),git(destination,"rev-parse","main").strip());assertEquals(old,head(bare));
    }
    @Test void nonFastForwardAndMovedServerRefsAreRefusals()throws Exception {
        var old=plan(Action.PUSH);serverCommit("server.txt","server\n");var moved=write(old);assertFalse(moved.succeeded());assertEquals(head(other),git(bare,"rev-parse","main").strip());
        assertTrue(write(plan(Action.FETCH)).succeeded());Files.writeString(work.resolve("local.txt"),"local\n");git(work,"add",".");git(work,"commit","-m","LOCAL DIVERGENCE");var rejected=write(plan(Action.PUSH));assertFalse(rejected.succeeded());assertEquals(head(other),git(bare,"rev-parse","main").strip());
    }
    @Test void selectedTagsAndSeparateServerDeletionPreserveLocalRefs()throws Exception {
        git(work,"tag","-a","v1","-m","VERSION");git(work,"tag","local-only");String local=git(work,"show-ref");var tags=plan(selection(Action.PUSH_TAGS,"","",false,List.of("v1")));assertTrue(write(tags).succeeded());assertEquals(git(work,"rev-parse","v1").strip(),git(bare,"rev-parse","refs/tags/v1").strip());assertEquals("",git(bare,"for-each-ref","--format=%(refname)","refs/tags/local-only"));
        assertTrue(write(plan(selection(Action.DELETE_TAG,"","v1",false,List.of()))).succeeded());assertEquals("",git(bare,"for-each-ref","--format=%(refname)","refs/tags/v1"));assertEquals(local,git(work,"show-ref"));
        git(work,"push","origin","main:remove-me");assertTrue(write(plan(selection(Action.DELETE_BRANCH,"","remove-me",false,List.of()))).succeeded());assertEquals("",git(bare,"for-each-ref","--format=%(refname)","refs/heads/remove-me"));assertTrue(git(work,"show-ref").contains("refs/heads/main"));
    }
    @Test void aServerHookCanRejectOneTagWithoutHidingTheOtherResult()throws Exception {
        git(work,"tag","good");git(work,"tag","bad");Path hook=bare.resolve("hooks/update");Files.writeString(hook,"#!/bin/sh\ntest \"$1\" != refs/tags/bad\n");assertTrue(hook.toFile().setExecutable(true));var result=write(plan(selection(Action.PUSH_TAGS,"","",false,List.of("good","bad"))));
        assertFalse(result.succeeded());assertTrue(result.items().stream().anyMatch(i->i.target().endsWith("/good")&&i.outcome()==RepositoryStage.Outcome.APPLIED));assertTrue(result.items().stream().anyMatch(i->i.target().endsWith("/bad")&&i.outcome()!=RepositoryStage.Outcome.APPLIED));
    }
    @Test void pullIgnoresImplicitRebaseAndFastForwardsExactPreparedOid()throws Exception {
        serverCommit("server.txt","incoming\n");git(work,"config","pull.rebase","true");var before=head(work);var request=plan(Action.PULL_FF);assertEquals(before,head(work));assertFalse(request.paths().isEmpty());var result=write(request);assertTrue(result.succeeded(),result.message());assertEquals(head(other),head(work));assertEquals("incoming\n",Files.readString(work.resolve("server.txt")));assertEquals("",git(work,"diff","--cached","--name-only"));
    }
    @ParameterizedTest @EnumSource(value = Action.class, names = {"PULL_FF", "PULL_MERGE", "PULL_REBASE"})
    void pullPreparationStartsItsLocalReadBudgetAfterASlowSuccessfulRemoteQuery(Action action) throws Exception {
        Assumptions.assumeFalse(System.getProperty("os.name").startsWith("Windows"));
        serverCommit("server.txt", "incoming\n");
        Path wrapper = root.resolve("slow-git");
        Files.writeString(wrapper, "#!/bin/sh\nfor arg do\n case \"$arg\" in ls-remote) sleep 4 ;; esac\ndone\nexec git \"$@\"\n");
        assertTrue(wrapper.toFile().setExecutable(true));
        var network = new GitNetwork(service, new GitProcess(wrapper.toString(), env, 8 * 1024 * 1024, 65536),
            Duration.ofSeconds(3).toNanos(), Duration.ofSeconds(30).toNanos());
        var selected = new Selection(catalog(), action, "origin", "main", "main", false, List.of());
        String before = head(work), target = head(other);
        var prepared = network.prepare(selected, Authentication.NONE, () -> false);
        assertEquals(target, prepared.updates().getFirst().after());
        assertEquals(before, head(work)); assertFalse(Files.exists(work.resolve("server.txt")));
        var result = write(prepared);
        assertTrue(result.succeeded(), result.message());
        assertEquals(target, head(work)); assertEquals("incoming\n", Files.readString(work.resolve("server.txt")));
    }
    @Test void pullRefusesChangedSavedInputsAndDivergenceWithoutChoosingAnotherStrategy()throws Exception {
        serverCommit("file.txt","server changed\n");var request=plan(Action.PULL_FF);String before=head(work);Files.writeString(work.resolve("file.txt"),"local changed\n");assertFalse(write(request).succeeded());assertEquals(before,head(work));assertEquals("local changed\n",Files.readString(work.resolve("file.txt")));
        git(work,"add",".");git(work,"commit","-m","DIVERGE");assertInstanceOf(Failure.class,service.prepareNetwork(selection(Action.PULL_FF,"main","main",false,List.of()),Authentication.NONE,()->false));
    }
    @Test void cloneResolvesRelativeLocalSourcesFromTheApplicationDirectoryAndRetainsUrlAliases()throws Exception {
        Path application=Path.of("").toAbsolutePath();
        Path generated=application.resolve("build");Files.createDirectories(generated);
        Path owned=Files.createTempDirectory(generated,"relative-clone-");
        try {
            Path source=owned.resolve("server with spaces.git");git(root,"clone","--bare",bare.toString(),source.toString());
            String relative=application.relativize(source).toString();
            for(String url:List.of(relative,"./"+relative)) {
                Path target=root.resolve(UUID.randomUUID().toString());
                var request=new Creation(CreationKind.CLONE,target.toUri().toString(),url,"",false);
                var result=write(request);assertTrue(result.succeeded(),result.message());
                assertEquals(head(bare),head(target));assertTrue(service.checkWrite(request,result.token()).succeeded());
            }
            git(work,"config","--global","url."+source+".insteadOf","fixture:source");
            Path target=root.resolve("clone-alias");
            var result=write(new Creation(CreationKind.CLONE,target.toUri().toString(),"fixture:source","",false));
            assertTrue(result.succeeded(),result.message());assertEquals(head(bare),head(target));
        } finally { GitChangeState.remove(owned); }
    }
    @Test void cloneAndInitAreAvailableWithoutARepositoryAndPreserveExistingFiles()throws Exception {
        Path clone=root.resolve("new-clone");var result=write(new Creation(CreationKind.CLONE,clone.toUri().toString(),bare.toString(),"",false));assertTrue(result.succeeded(),result.message());assertEquals(head(work),head(clone));assertEquals("origin/main",git(clone,"rev-parse","--abbrev-ref","main@{upstream}").strip());
        Path occupied=Files.createDirectory(root.resolve("occupied"));Files.writeString(occupied.resolve("keep.txt"),"keep");assertFalse(write(new Creation(CreationKind.CLONE,occupied.toUri().toString(),bare.toString(),"",false)).succeeded());assertEquals("keep",Files.readString(occupied.resolve("keep.txt")));assertFalse(Files.exists(occupied.resolve(".git")));
        var initialized=write(new Creation(CreationKind.INIT,occupied.toUri().toString(),"","fresh",false));assertTrue(initialized.succeeded(),initialized.message());assertEquals("fresh",git(occupied,"symbolic-ref","--short","HEAD").strip());assertEquals("keep",Files.readString(occupied.resolve("keep.txt")));
    }
    String git(Path directory,String...args)throws Exception {
        var cmd=new ArrayList<>(List.of("git","-c","user.name=Fixture","-c","user.email=fixture@example.invalid","-c","commit.gpgsign=false","-c","tag.gpgsign=false"));cmd.addAll(List.of(args));var builder=new ProcessBuilder(cmd).directory(directory.toFile());builder.environment().clear();builder.environment().putAll(env);var process=builder.start();String stdout=new String(process.getInputStream().readAllBytes(),StandardCharsets.UTF_8);String stderr=new String(process.getErrorStream().readAllBytes(),StandardCharsets.UTF_8);assertTrue(process.waitFor(15,TimeUnit.SECONDS));assertEquals(0,process.exitValue(),stderr);return stdout;
    }
}
