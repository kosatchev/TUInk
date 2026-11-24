package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryStash.Plan;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Git prepares the exact reflog edit; native ref and packed-ref locks bind publication to its full original bytes. */
final class GitPreparedReflog {
    private static final List<String> FILES=List.of("packed-refs","logs/refs/stash","refs/stash");
    final GitChangeState.State expected;
    final Map<String,byte[]> before,after;
    private GitPreparedReflog(GitChangeState.State expected,Map<String,byte[]> before,Map<String,byte[]> after){this.expected=expected;this.before=before;this.after=after;}
    static GitPreparedReflog prepare(GitProcess process,GitReadContext read,Plan plan,GitPreparedChange change,long timeout)throws IOException,InterruptedException {
        var storage=read.run(true,"config","--get","extensions.refStorage");
        if(storage.exitCode()==0&&!GitReadContext.utf8(storage.stdout()).strip().equals("files"))throw GitReadContext.invalid("Automatic stash cleanup needs a supported files ref backend; stash retained");
        var ref=change.expected.refs().entries().get("refs/stash");if(ref==null||!ref.symbolic().isEmpty())throw GitReadContext.invalid("Stash cleanup needs a direct refs/stash identity");
        Path common=Path.of(java.net.URI.create(read.location().commonDirectory()));var before=capture(common);
        Path git=change.objects.getParent(),root=git.getParent();
        // The producer's objects/config stay isolated; importing the original raw reflog retains duplicate entry identity.
        for(String name:FILES){Path destination=git.resolve(name);byte[] bytes=before.get(name);if(bytes!=null){Files.createDirectories(destination.getParent());Files.write(destination,bytes);}else Files.deleteIfExists(destination);}
        var isolated=process.isolated(common.resolve("objects"));var location=new RepositorySnapshot.Location(root.toUri().toString(),git.toUri().toString(),git.toUri().toString());
        var sandbox=new GitReadContext(isolated,timeout,location,read.cancelled,read.limits);
        var result=sandbox.runInput(new byte[0],"stash","drop","--quiet",plan.selection().entry().selector());GitChangeSandbox.require(result,"Cannot prepare exact stash record removal");
        var expected=new GitChangeState.State(change.expected.index(),change.expected.files(),GitChangeState.Refs.capture(sandbox));
        return new GitPreparedReflog(expected,before,capture(git));
    }
    void publish(GitProcess process,GitReadContext read,GitPreparedChange change,GitChangeState.VerifiedChange verified,
                 GitChangeJournal journal,long deadline,BooleanSupplier stop)throws IOException,InterruptedException {
        Path common=Path.of(java.net.URI.create(read.location().commonDirectory())),packedLock=common.resolve("packed-refs.lock");
        boolean acquired=false;
        try(var packed=FileChannel.open(packedLock,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)){
            acquired=true;
            String object=change.expected.refs().entries().get("refs/stash").object().value();
            try(var lease=process.lockRef(read.root(),read.gitDirectory(),"refs/stash",object,change.directory.resolve("no-hooks"),deadline,stop)){
                var state=GitChangeState.State.capture(read,change.paths);
                if(!verified.matches(change.id(),state)||!same(before,capture(common)))throw GitReadContext.changed("Stash record or verified files changed before cleanup; entry retained");
                publishMetadata(common,FILES,before,after);
            }
        }finally{if(acquired)Files.deleteIfExists(packedLock);}
        var actual=GitChangeState.State.capture(read,change.paths);
        if(!expected.equals(actual))throw GitReadContext.changed("Cleanup result changed concurrently; recovery data retained");
        change.completed=expected;
    }
    static Map<String,byte[]> capture(Path common)throws IOException {
        var result=new LinkedHashMap<String,byte[]>();
        for(String name:FILES){Path path=common.resolve(name);checkMetadataPath(common,path);result.put(name,Files.exists(path,LinkOption.NOFOLLOW_LINKS)?GitLocalOperation.fileBytes(path,32*1024*1024):null);}
        return Collections.unmodifiableMap(result);
    }
    static boolean same(Map<String,byte[]> one,Map<String,byte[]> two){for(String name:FILES)if(!Arrays.equals(one.get(name),two.get(name)))return false;return true;}
    static void publishMetadata(Path root,List<String> files,Map<String,byte[]> before,Map<String,byte[]> after)throws IOException {
        for(String name:files){byte[] next=after.get(name);if(Arrays.equals(before.get(name),next))continue;
            Path target=root.resolve(name);checkMetadataPath(root,target);
            if(next==null)Files.deleteIfExists(target);
            else {Files.createDirectories(target.getParent());Path temporary=Files.createTempFile(target.getParent(),"tuink-finalize-",".tmp");
                try{Files.write(temporary,next);if(Files.exists(target)&&Files.getFileStore(target).supportsFileAttributeView("posix"))Files.setPosixFilePermissions(temporary,Files.getPosixFilePermissions(target,LinkOption.NOFOLLOW_LINKS));GitChangeJournal.forceFile(temporary);Files.move(temporary,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}
                finally{Files.deleteIfExists(temporary);}
            }
            GitChangeJournal.forceDirectory(target.getParent());
        }
    }
    static void checkMetadataPath(Path common,Path path)throws IOException {for(Path p=path;p!=null&&!p.equals(common);p=p.getParent())if(Files.isSymbolicLink(p))throw GitReadContext.invalid("Git metadata publication cannot traverse symbolic links");}
}
