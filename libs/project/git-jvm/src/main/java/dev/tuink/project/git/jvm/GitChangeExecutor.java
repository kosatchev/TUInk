package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.BooleanSupplier;

/** One publication protocol for prepared local changes. A caller cannot authorize cleanup with a boolean. */
final class GitChangeExecutor {
    @FunctionalInterface interface Revalidate {void run()throws IOException,InterruptedException;}
    @FunctionalInterface interface Cleanup {void run(GitChangeState.VerifiedChange verified)throws IOException,InterruptedException;}
    record Result(GitChangeState.VerifiedChange verified,GitChangeJournal journal,boolean conflicts,String message) {}
    private final GitProcess process;private final GitReadContext read;private final long deadline;private final BooleanSupplier stop;private final RepositoryOperation.Monitor monitor;
    GitChangeExecutor(GitProcess process,GitReadContext read,long deadline,BooleanSupplier stop,RepositoryOperation.Monitor monitor){this.process=process;this.read=read;this.deadline=deadline;this.stop=stop;this.monitor=monitor;}
    Result publish(GitPreparedChange prepared,String label,String stashObject,Revalidate validate,Runnable attempted)throws IOException,InterruptedException {
        prepared.validate(read);validate.run();
        GitChangeDirectories.inspect(read,prepared);
        byte[] message=("Prepared Git change "+prepared.id()+"\n").getBytes(StandardCharsets.US_ASCII);monitor.output(RepositoryOperation.Stream.STDOUT,message,0,message.length);check();
        GitChangeJournal journal=GitChangeJournal.create(process,read,prepared,label,stashObject,deadline,stop);prepared.recovery=journal.directory.toUri().toString();
        Path index=read.gitDirectory().resolve("index"),lock=index.resolveSibling("index.lock");boolean acquired=false,published=false;
        try(var channel=FileChannel.open(lock,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)){
            acquired=true;
            try(var head=GitPreparedHead.lock(process,read,prepared.before.refs(),prepared.directory.resolve("no-hooks"),deadline,stop)){
                prepared.validate(read);validate.run();check();
                var directories=GitChangeDirectories.inspect(read,prepared);journal.state("PUBLISHING");
                importObjects(prepared);check();
                // Create publishes its recoverable stash object before removing any saved working file.
                publishRefs(prepared,attempted);
                GitFilePublication.publish(read,prepared.before.files(),prepared.resultFiles,journal.directory.resolve("displaced"),attempted);
                if(!prepared.candidate.preserveIndexBytes()){
                    Path publicationIndex=prepared.directory.resolve("publication.index");Files.copy(prepared.index,publicationIndex);
                    if(!prepared.expectedAttributes.equals(GitChangeSandbox.attributes(read,prepared.paths)))throw GitReadContext.changed("Attributes changed before index publication; recovery retained");
                    var refreshed=read.runIndex(publicationIndex,"-c","core.hooksPath="+prepared.directory.resolve("no-hooks"),"update-index","--refresh");
                    if(refreshed.exitCode()!=0&&refreshed.exitCode()!=1)GitChangeSandbox.require(refreshed,"Cannot refresh publication index");
                    if(!GitChangeState.Index.capture(read,publicationIndex).equals(prepared.expected.index()))throw GitReadContext.changed("Index refresh changed logical index state; recovery retained");
                    byte[] bytes=GitLocalOperation.fileBytes(publicationIndex,32*1024*1024);ByteBuffer data=ByteBuffer.wrap(bytes);
                    while(data.hasRemaining()){check();channel.write(data);}channel.force(true);
                    if(Files.exists(index,LinkOption.NOFOLLOW_LINKS)&&Files.getFileStore(index).supportsFileAttributeView("posix"))Files.setPosixFilePermissions(lock,Files.getPosixFilePermissions(index,LinkOption.NOFOLLOW_LINKS));
                    channel.close();monitor.phase(RepositoryOperation.Phase.PUBLISHING);attempted.run();Files.move(lock,index,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);published=true;GitChangeJournal.forceDirectory(index.getParent());
                }
                if(prepared.headChange!=null){attempted.run();prepared.headChange.publish(read);}
                prepared.requireExecutionEnvironment(read);
                if(prepared.runsHooks())runHooks(prepared);
                monitor.phase(RepositoryOperation.Phase.RECONCILING);var verified=prepared.verify(read);
                if(verified==null){journal.state("DIVERGED");return new Result(null,journal,prepared.candidate.conflicts(),"Actual files, index or refs differ from the prepared result; recovery retained");}
                journal.state(prepared.candidate.conflicts()?"CONFLICTED":"VERIFIED");
                prepared.completed=prepared.expected;
                return new Result(verified,journal,prepared.candidate.conflicts(),prepared.runsHooks()?"External hooks ran; recovery retained and automatic cleanup disabled":"Prepared Git result verified");
            }
        }catch(IOException|InterruptedException|RuntimeException failure){try{journal.state("INTERRUPTED");}catch(IOException journalFailure){failure.addSuppressed(journalFailure);}throw failure;}
        finally{if(acquired&&!published)Files.deleteIfExists(lock);}
    }
    void finalizeChange(GitPreparedChange prepared,Result result,Cleanup cleanup)throws IOException,InterruptedException {
        check();if(result.verified()==null||result.conflicts()||prepared.runsHooks())throw GitReadContext.changed("Result is not eligible for automatic cleanup; stash and recovery retained");
        Path lock=read.gitDirectory().resolve("index.lock");boolean acquired=false;
        try(var channel=FileChannel.open(lock,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)){
            acquired=true;
            try(var head=GitPreparedHead.lock(process,read,prepared.expected.refs(),prepared.directory.resolve("no-hooks"),deadline,stop)){
                var actual=GitChangeState.State.capture(read,prepared.paths);
                if(!result.verified().matches(prepared.id(),actual)||prepared.verify(read)==null)throw GitReadContext.changed("Verified result changed before cleanup; stash retained");
                result.journal().state("FINALIZING");cleanup.run(result.verified());result.journal().state("COMPLETED");
            }
        }finally{if(acquired)Files.deleteIfExists(lock);}
    }
    private void importObjects(GitPreparedChange prepared)throws IOException,InterruptedException {
        var ids=new StringBuilder();
        try(var walk=Files.walk(prepared.objects)){for(var file:walk.filter(Files::isRegularFile).toList()){
            Path relative=prepared.objects.relativize(file);if(relative.getNameCount()==2){String id=relative.getName(0).toString()+relative.getName(1);if(id.matches("[0-9a-f]{40}|[0-9a-f]{64}"))ids.append(id).append('\n');}
        }}
        if(ids.isEmpty())return;Path pack=prepared.directory.resolve("objects.pack");
        var args=List.of("--git-dir="+prepared.objects.getParent(),"--no-replace-objects","pack-objects","--stdout","--no-reuse-delta");
        // Use the producer's Git environment so its alternate object store stays read-only.
        GitProcess.Output output;
        try(var stream=Files.newOutputStream(pack)){output=process.isolated(Path.of(java.net.URI.create(read.location().commonDirectory())).resolve("objects")).runToInput(prepared.directory,args,ids.toString().getBytes(StandardCharsets.US_ASCII),deadline,stop,stream,128L*1024*1024);}
        GitChangeSandbox.require(output,"Cannot package prepared Git objects");
        var published=process.write(read.root(),List.of("--git-dir="+read.gitDirectory(),"unpack-objects","-q"),GitLocalOperation.fileBytes(pack,128*1024*1024),null,deadline,stop,monitor);
        GitChangeSandbox.require(published,"Cannot publish prepared Git objects");
    }
    private void publishRefs(GitPreparedChange prepared,Runnable attempted)throws IOException,InterruptedException {
        var before=prepared.before.refs();var after=prepared.expected.refs();
        for(var item:after.entries().entrySet())if(!Objects.equals(item.getValue(),before.entries().get(item.getKey()))){
            var old=before.entries().get(item.getKey());
            if(old!=null&&!old.symbolic().isEmpty()&&old.symbolic().equals(item.getValue().symbolic()))continue;
            if(!item.getValue().symbolic().isEmpty())throw GitReadContext.invalid("Prepared symbolic ref changes require a dedicated recipe");
            attempted.run();write(prepared,"update-ref","--create-reflog","-m",item.getKey().equals("refs/stash")?stashMessage(item.getValue().object().value()):"TUInk prepared change",item.getKey(),item.getValue().object().value(),old==null?"0".repeat(item.getValue().object().value().length()):old.object().value());
        }
        for(String name:before.entries().keySet())if(!after.entries().containsKey(name)){attempted.run();write(prepared,"update-ref","-d",name,before.entries().get(name).object().value());}
    }
    private String stashMessage(String object)throws IOException,InterruptedException {return GitReadContext.utf8(read.query(true,"show","-s","--format=%s",object)).strip();}
    private void runHooks(GitPreparedChange prepared)throws IOException,InterruptedException {
        if(prepared.headChange!=null&&prepared.environment.executableHooks().contains("post-checkout")){
            Path hook=GitChangeSandbox.hooks(read).resolve("post-checkout");
            if(Files.isRegularFile(hook)&&Files.isExecutable(hook))hook(hook,List.of(prepared.before.refs().head().objectId(),prepared.expected.refs().head().objectId(),"1"));
        }
        if(!prepared.candidate.preserveIndexBytes()&&prepared.environment.executableHooks().contains("post-index-change")){Path hook=GitStage.postIndexHook(read);if(hook!=null)hook(hook,List.of("0","0"));}
    }
    private void hook(Path hook,List<String> args)throws IOException,InterruptedException {
        var output=process.hook(read.root(),hook,args,Map.of("GIT_DIR",read.gitDirectory().toString(),"GIT_WORK_TREE",read.root().toString(),"GIT_INDEX_FILE",read.gitDirectory().resolve("index").toString()),deadline,stop,monitor);
        GitChangeSandbox.require(output,"Prepared change published; hook failed; recovery retained");
    }
    private void write(GitPreparedChange prepared,String...args)throws IOException,InterruptedException {var list=new ArrayList<>(List.of("--git-dir="+read.gitDirectory(),"--work-tree="+read.root(),"--no-replace-objects"));if(!prepared.environment.executableHooks().contains("reference-transaction"))list.addAll(List.of("-c","core.hooksPath="+prepared.directory.resolve("no-hooks")));list.addAll(List.of(args));GitChangeSandbox.require(process.write(read.root(),list,new byte[0],null,deadline,stop,monitor),"Cannot publish prepared reference");}
    private void check()throws IOException,InterruptedException {GitWriteCoordinator.check(deadline,stop);}
    private void forceParents(Path directory)throws IOException {
        for(Path path=directory;path!=null&&path.startsWith(read.root());path=path.getParent())GitChangeJournal.forceDirectory(path);
    }
    static ArrayList<GitPath> changedPaths(GitPreparedChange prepared){
        return GitFilePublication.changedPaths(prepared.before.files(),prepared.expected.files());
    }
    private static int depth(GitPath path){int depth=0;for(byte b:path.bytes())if(b=='/')depth++;return depth;}
}
