package dev.tuink.project.git.jvm;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import java.nio.file.*;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GitCheckoutProtectionTest {
    @TempDir Path root;
    GitNetworkTest f;
    @BeforeEach void fixture() throws Exception {
        f=new GitNetworkTest(); f.root=root; f.fixture();
        Files.writeString(f.work.resolve(".gitignore"),"local.txt\nlocal-dir\n");
        f.git(f.work,"add",".gitignore"); f.git(f.work,"commit","-m","IGNORE LOCAL DATA");
        f.git(f.work,"push"); f.git(f.other,"pull","--ff-only");
        Files.writeString(f.other.resolve("local.txt"),"incoming file\n");
        Files.createDirectory(f.other.resolve("local-dir"));
        Files.writeString(f.other.resolve("local-dir/file.txt"),"incoming nested file\n");
        f.git(f.other,"add","-f","local.txt","local-dir/file.txt");
        f.git(f.other,"commit","-m","TRACK PREVIOUSLY IGNORED PATHS"); f.git(f.other,"push");
        f.git(f.work,"fetch"); f.git(f.work,"branch","topic","origin/main");
    }
    RepositoryWrite.Request prepare(String kind) throws Exception {
        var context=f.context();
        return switch(kind) {
            case "switch" -> {
                String oid=f.git(f.work,"rev-parse","topic").strip();
                var target=new RepositoryRefs.Target(context.location(),context.head(),"refs/heads/topic",oid,oid);
                var result=f.service.refPreview(target,()->false);
                yield result instanceof RepositoryRefs.Ready ready ? new RepositoryRefs.Change(ready.preview(),RepositoryRefs.Action.SWITCH,"",null,false,"",false,false) : null;
            }
            case "merge" -> {
                var state=((RepositoryMerge.StateReady)f.service.mergeState(context,()->false)).state();
                var result=f.service.prepareMerge(state,"topic",()->false);
                yield result instanceof RepositoryMerge.PlanReady ready ? ready.plan() : null;
            }
            case "rebase" -> {
                var result=f.service.rewriteDraft(new RepositoryRewrite.Spec(context,RepositoryRewrite.Mode.REBASE,"","topic","",0,false),()->false);
                if(!(result instanceof RepositoryRewrite.DraftReady ready))yield null;
                var plan=f.service.prepareRewrite(ready.draft(),ready.draft().steps(),()->false);
                yield plan instanceof RepositoryRewrite.PlanReady prepared ? prepared.plan() : null;
            }
            default -> {
                var action=RepositoryNetwork.Action.valueOf(kind);
                var selection=f.selection(action,"main","main",false,List.of());
                var plan=f.service.prepareNetwork(selection,RepositoryNetwork.Authentication.NONE,()->false);
                yield plan instanceof RepositoryNetwork.PlanReady prepared ? prepared.plan() : null;
            }
        };
    }
    @Test void unrelatedTrackedRawNamesDoNotPreventASafeBranchSwitch() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(java.io.File.separatorChar=='/');
        Path raw=Path.of(java.net.URI.create(f.work.toUri().toASCIIString()+"raw-%FF.txt"));
        Files.writeString(raw,"same raw file\n");f.git(f.work,"add",".");f.git(f.work,"commit","-m","RAW MAIN");
        f.git(f.work,"switch","topic");Files.writeString(raw,"same raw file\n");
        f.git(f.work,"add",".");f.git(f.work,"commit","-m","RAW TOPIC");f.git(f.work,"switch","main");
        var request=prepare("switch");assertNotNull(request);
        var result=f.service.write(request,RepositoryOperation.Monitor.NONE,()->false);
        assertTrue(result.succeeded(),result.message());assertEquals("topic",f.git(f.work,"branch","--show-current").strip());
        assertEquals("same raw file\n",Files.readString(raw));
    }
    @ParameterizedTest @ValueSource(strings={"ordinary","ignored","raw","symlink"})
    void aTrackedNameDoesNotAuthorizeCheckoutOverReplacementDirectoryContents(String kind)throws Exception {
        f.git(f.work,"update-index","--assume-unchanged","file.txt");Files.delete(f.work.resolve("file.txt"));
        Files.createDirectories(f.work.resolve("file.txt/sub"));Path data=f.work.resolve("file.txt/sub/precious.txt");
        if(kind.equals("raw")) {
            org.junit.jupiter.api.Assumptions.assumeTrue(java.io.File.separatorChar=='/');
            data=Path.of(java.net.URI.create(f.work.toUri()+"file.txt/sub/raw-%FF"));
        }
        if(kind.equals("symlink"))Files.createSymbolicLink(data,Path.of("missing-target"));else Files.writeString(data,"precious\n");
        if(kind.equals("ignored"))Files.writeString(f.work.resolve(".git/info/exclude"),"precious.txt\n");
        var read=new GitReadContext(new GitProcess("git",f.env,8*1024*1024,65536),java.time.Duration.ofSeconds(15).toNanos(),f.state().location(),()->false);
        assertThrows(java.io.IOException.class,()->GitLocalOperation.protectCheckout(read,List.of(new GitPath("file.txt".getBytes(java.nio.charset.StandardCharsets.UTF_8)))));
        assertTrue(Files.exists(data,LinkOption.NOFOLLOW_LINKS));
        if(!kind.equals("symlink"))assertEquals("precious\n",Files.readString(data));
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void nonRecursiveCheckoutKeepsChildOwnershipButRejectsAFileObstruction(boolean obstruction)throws Exception {
        f.git(f.work,"-c","protocol.file.allow=always","submodule","add",f.bare.toString(),"nested");
        var location=f.state().location();
        if(obstruction)GitChangeState.remove(f.work.resolve("nested"));
        Path data=f.work.resolve(obstruction?"nested":"nested/precious.txt");Files.writeString(data,"child-owned data\n");
        var read=new GitReadContext(new GitProcess("git",f.env,8*1024*1024,65536),java.time.Duration.ofSeconds(15).toNanos(),location,()->false);
        var paths=List.of(new GitPath("nested".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        if(obstruction)assertThrows(java.io.IOException.class,()->GitLocalOperation.protectCheckout(read,paths));
        else GitLocalOperation.protectCheckout(read,paths);
        assertEquals("child-owned data\n",Files.readString(data));
    }
    @ParameterizedTest @ValueSource(strings={"switch","merge","rebase","PULL_FF","PULL_MERGE","PULL_REBASE"})
    void ignoredFileIsKeptWhenAlreadyPresentAtReview(String kind) throws Exception {
        Files.writeString(f.work.resolve("local.txt"),"unique local data\n");
        String head=f.head(f.work); byte[] index=Files.readAllBytes(f.work.resolve(".git/index"));
        var request=prepare(kind);
        if(request!=null)assertFalse(f.service.write(request,RepositoryOperation.Monitor.NONE,()->false).succeeded());
        assertEquals(head,f.head(f.work)); assertArrayEquals(index,Files.readAllBytes(f.work.resolve(".git/index")));
        assertEquals("unique local data\n",Files.readString(f.work.resolve("local.txt")));
    }
    @ParameterizedTest @ValueSource(strings={"switch","merge","rebase","PULL_FF","PULL_MERGE","PULL_REBASE"})
    void anIgnoredDirectoryObstructionCreatedAfterReviewIsKept(String kind) throws Exception {
        var request=prepare(kind); assertNotNull(request,"Unobstructed checkout must be reviewable");
        Files.writeString(f.work.resolve("local-dir"),"local file blocks incoming directory\n");
        String head=f.head(f.work); byte[] index=Files.readAllBytes(f.work.resolve(".git/index"));
        var result=f.service.write(request,RepositoryOperation.Monitor.NONE,()->false);
        assertFalse(result.succeeded(),result.message()); assertEquals(head,f.head(f.work));
        assertArrayEquals(index,Files.readAllBytes(f.work.resolve(".git/index")));
        assertEquals("local file blocks incoming directory\n",Files.readString(f.work.resolve("local-dir")));
        assertFalse(Files.exists(f.work.resolve("local.txt")));
    }

    @ParameterizedTest @ValueSource(strings={"switch","merge","PULL_FF","PULL_MERGE"})
    void nativeCheckoutRefusesAnIgnoredFileAppearingAtDispatch(String kind) throws Exception {
        var request=prepare(kind); assertNotNull(request);
        String head=f.head(f.work); byte[] index=Files.readAllBytes(f.work.resolve(".git/index"));
        var monitor=new RepositoryOperation.Monitor() {
            @Override public void phase(RepositoryOperation.Phase phase) {
                if(phase==RepositoryOperation.Phase.RUNNING)try {
                    Files.writeString(f.work.resolve("local.txt"),"arrived at dispatch\n");
                }catch(java.io.IOException failure){throw new AssertionError(failure);}
            }
        };
        var result=f.service.write(request,monitor,()->false);
        assertFalse(result.succeeded(),result.message()); assertEquals(head,f.head(f.work));
        assertArrayEquals(index,Files.readAllBytes(f.work.resolve(".git/index")));
        assertEquals("arrived at dispatch\n",Files.readString(f.work.resolve("local.txt")));
    }
}
