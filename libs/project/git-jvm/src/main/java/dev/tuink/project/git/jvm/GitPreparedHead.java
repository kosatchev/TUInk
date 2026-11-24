package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Exact native HEAD/reflog artifacts, published while both HEAD and its original branch are locked. */
final class GitPreparedHead {
    private static final List<String> FILES=List.of("logs/HEAD","HEAD");
    final Map<String,byte[]> before,after;
    private GitPreparedHead(Map<String,byte[]> before,Map<String,byte[]> after){this.before=before;this.after=after;}
    static GitPreparedHead prepare(GitChangeSandbox sandbox,GitReadContext source,GitChangeState.Refs beforeRefs,GitChangeState.Refs afterRefs)throws IOException,InterruptedException {
        var before=capture(source.gitDirectory());
        for(String name:FILES){Path target=sandbox.git.resolve(name);byte[] bytes=before.get(name);
            if(bytes==null)Files.deleteIfExists(target);else {Files.createDirectories(target.getParent());Files.write(target,bytes);}
        }
        var head=afterRefs.head();
        if(head.kind()==RepositorySnapshot.HeadKind.DETACHED)sandbox.command("update-ref","--no-deref","-m","TUINK prepared checkout","HEAD",head.objectId(),beforeRefs.head().objectId());
        else sandbox.command("symbolic-ref","-m","TUINK prepared checkout","HEAD","refs/heads/"+head.name());
        if(!GitChangeState.Refs.capture(sandbox.read).equals(afterRefs))throw GitReadContext.invalid("Prepared HEAD metadata differs from the intended references");
        return new GitPreparedHead(before,capture(sandbox.git));
    }
    void validate(GitReadContext read)throws IOException {
        if(!same(before,capture(read.gitDirectory())))throw GitReadContext.changed("HEAD or its reflog changed after Review; prepare the result again");
    }
    void publish(GitReadContext read)throws IOException {
        validate(read);GitPreparedReflog.publishMetadata(read.gitDirectory(),FILES,before,after);
    }
    private static Map<String,byte[]> capture(Path directory)throws IOException {
        var out=new LinkedHashMap<String,byte[]>();
        for(String name:FILES){Path file=directory.resolve(name);GitPreparedReflog.checkMetadataPath(directory,file);out.put(name,Files.exists(file,LinkOption.NOFOLLOW_LINKS)?GitLocalOperation.fileBytes(file,32*1024*1024):null);}
        if(out.get("HEAD")==null)throw GitReadContext.invalid("Prepared local changes need an ordinary HEAD file");return Collections.unmodifiableMap(out);
    }
    private static boolean same(Map<String,byte[]> a,Map<String,byte[]> b){for(String name:FILES)if(!Arrays.equals(a.get(name),b.get(name)))return false;return true;}
    static GitProcess.RefLease lock(GitProcess process,GitReadContext read,GitChangeState.Refs before,Path noHooks,long deadline,BooleanSupplier stop)throws IOException,InterruptedException {
        String object=before.head().objectId();
        if(object.isEmpty()){String format=GitReadContext.utf8(read.query(true,"rev-parse","--show-object-format")).strip();object="0".repeat(format.equals("sha256")?64:40);}
        // A native dereferencing verify of HEAD locks HEAD and its referent in one transaction.
        // Revalidating the symbolic identity under that lease also rejects a same-OID branch switch.
        return process.lockRef(read.root(),read.gitDirectory(),"HEAD",object,noHooks,deadline,stop);
    }
}
