package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryLfs.*;
import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

/** Positive cases use the real extension and its built-in local file transport. */
class GitLfsTest {
    @TempDir Path root;GitNetworkTest f;Path binary;
    @BeforeEach void setup()throws Exception {
        f=new GitNetworkTest();f.root=root;f.fixture();String configured=System.getenv("TUINK_TEST_LFS");binary=configured==null?null:Path.of(configured);
        if(binary==null)for(String directory:System.getenv("PATH").split(java.io.File.pathSeparator)){Path candidate=Path.of(directory,"git-lfs");if(Files.isExecutable(candidate)){binary=candidate;break;}}
        if(binary!=null){f.env.put("PATH",binary.getParent()+java.io.File.pathSeparator+f.env.get("PATH"));f.service=new GitCliRepositoryService("git",f.env,Duration.ofSeconds(30),8*1024*1024,65536,5000);}
    }
    void lfs()throws Exception{Assumptions.assumeTrue(binary!=null&&Files.isExecutable(binary),"Real Git LFS integration needs git-lfs on PATH or TUINK_TEST_LFS");git("lfs","install","--local");}
    String git(String...args)throws Exception{return f.git(f.work,args);}
    Catalog catalog(){var r=f.service.lfs(f.context(),()->false);return assertInstanceOf(Ready.class,r,r.toString()).catalog();}
    Plan plan(Action action,String value){var r=f.service.prepareLfs(new Spec(catalog(),action,value),()->false);return assertInstanceOf(Prepared.class,r,r.toString()).plan();}
    RepositoryWrite.Result write(Plan p){return f.service.write(p,RepositoryOperation.Monitor.NONE,()->false);}
    void removeObjects()throws Exception{Path objects=f.work.resolve(".git/lfs/objects");if(Files.exists(objects))try(var walk=Files.walk(objects)){for(var path:walk.sorted(Comparator.reverseOrder()).toList())Files.delete(path);}}
    @Test void missingExtensionIsAnExplicitStateAndCannotPrepareAHiddenWrite()throws Exception {
        Path wrapper=root.resolve("git-without-lfs");Files.writeString(wrapper,"#!/bin/sh\nfor arg do if [ \"$arg\" = lfs ]; then exit 127; fi; done\nexec /usr/bin/git \"$@\"\n");assertTrue(wrapper.toFile().setExecutable(true));f.service=new GitCliRepositoryService(wrapper.toString(),f.env,Duration.ofSeconds(15),8*1024*1024,65536,5000);var c=catalog();assertFalse(c.installed());assertTrue(c.message().contains("not installed"));assertInstanceOf(Failure.class,f.service.prepareLfs(new Spec(c,Action.TRACK,"*.bin"),()->false));
    }
    @Test void trackAndUntrackRetainOtherAttributesIndexAndHistory()throws Exception {
        lfs();Files.writeString(f.work.resolve(".gitattributes"),"*.md text eol=lf\n");git("add",".gitattributes");git("commit","-m","ATTRIBUTES");String head=git("rev-parse","HEAD"),index=git("ls-files","--stage");var p=plan(Action.TRACK,"*.bin");var r=write(p);assertTrue(r.succeeded(),r.message());assertTrue(Files.readString(f.work.resolve(".gitattributes")).contains("*.bin filter=lfs"));assertEquals(index,git("ls-files","--stage"));assertEquals(head,git("rev-parse","HEAD"));
        r=write(plan(Action.UNTRACK,"*.bin"));assertTrue(r.succeeded(),r.message());assertEquals("*.md text eol=lf\n",Files.readString(f.work.resolve(".gitattributes")));
    }
    @Test void localFetchAndPullDistinguishPointerObjectAndContentBeyondTheTextInputLimit()throws Exception {
        lfs();git("lfs","track","*.bin");Path original=root.resolve("original-data"),asset=f.work.resolve("asset [x].bin");byte[] block=new byte[65536];Arrays.fill(block,(byte)42);try(var output=Files.newOutputStream(original)){for(int i=0;i<1088;i++)output.write(block);}Files.copy(original,asset);git("add",".");git("commit","-m","LARGE LFS FILE");git("push","origin","main");String head=git("rev-parse","HEAD"),index=git("ls-files","--stage"),pointer=git("show",":asset [x].bin");assertTrue(pointer.startsWith("version https://git-lfs.github.com/spec/v1"));Files.writeString(asset,pointer);removeObjects();
        var entry=catalog().entries().getFirst();assertFalse(entry.contentPresent());assertFalse(entry.objectAvailable());assertTrue(entry.size()>64L*1024*1024);var r=write(plan(Action.FETCH,"origin"));assertTrue(r.succeeded(),r.message());assertEquals(pointer,Files.readString(asset));entry=catalog().entries().getFirst();assertFalse(entry.contentPresent());assertTrue(entry.objectAvailable());
        var p=plan(Action.PULL,"origin");r=write(p);assertTrue(r.succeeded(),r.message());assertTrue(f.service.checkWrite(p,r.token()).succeeded());assertEquals(-1,Files.mismatch(original,asset));assertTrue(catalog().entries().getFirst().contentPresent());assertEquals(index,git("ls-files","--stage"));assertEquals(head,git("rev-parse","HEAD"));
    }
    @Test void staleAttributesAndDirtyCheckoutAreRefusedWithoutOverwriting()throws Exception {
        lfs();var p=plan(Action.TRACK,"*.bin");Files.writeString(f.work.resolve(".gitattributes"),"external edit\n");assertFalse(write(p).succeeded());assertEquals("external edit\n",Files.readString(f.work.resolve(".gitattributes")));Files.delete(f.work.resolve(".gitattributes"));Files.writeString(f.work.resolve("file.txt"),"dirty\n");assertInstanceOf(Failure.class,f.service.prepareLfs(new Spec(catalog(),Action.PULL,"origin"),()->false));assertEquals("dirty\n",Files.readString(f.work.resolve("file.txt")));
    }
    @Test void authenticationFailureAndCancellationKeepPointerAndIndex()throws Exception {
        lfs();git("lfs","track","*.bin");Path asset=f.work.resolve("data.bin");Files.writeString(asset,"payload\n");git("add",".");git("commit","-m","LFS");String pointer=git("show",":data.bin");Files.writeString(asset,pointer);removeObjects();
        var server=com.sun.net.httpserver.HttpServer.create(new java.net.InetSocketAddress("127.0.0.1",0),0);server.createContext("/",exchange->{exchange.getResponseHeaders().set("WWW-Authenticate","Basic realm=fixture");exchange.sendResponseHeaders(401,-1);exchange.close();});server.start();
        try{git("config","lfs.url","http://127.0.0.1:"+server.getAddress().getPort()+"/lfs");String index=git("ls-files","--stage");var p=plan(Action.PULL,"origin");assertFalse(f.service.write(p,RepositoryOperation.Monitor.NONE,()->true).succeeded());var r=write(p);assertFalse(r.succeeded());assertEquals(pointer,Files.readString(asset));assertEquals(index,git("ls-files","--stage"));assertFalse(catalog().entries().getFirst().objectAvailable());}finally{server.stop(0);}
    }
}
