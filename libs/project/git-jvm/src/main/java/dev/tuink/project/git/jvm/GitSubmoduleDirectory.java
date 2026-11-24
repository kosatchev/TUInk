package dev.tuink.project.git.jvm;

import dev.tuink.files.jvm.FileAccessAttributes;
import dev.tuink.project.git.*;
import java.io.IOException;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import java.util.function.BooleanSupplier;

/** A deinitialized child retains private Git state belonging to one superproject worktree. */
final class GitSubmoduleDirectory {
    record State(boolean present, String version, Set<String> locks, boolean active, boolean pending,
                 boolean bare, String worktree) {
        State { locks=Set.copyOf(locks); }
        String signature() { return version+new TreeSet<>(locks); }
    }
    private static final Set<String> ACTIVE=Set.of("MERGE_HEAD","MERGE_AUTOSTASH","CHERRY_PICK_HEAD",
        "REVERT_HEAD","REBASE_HEAD","rebase-merge","rebase-apply","sequencer","BISECT_START");
    private final GitProcess process;
    private final GitReadContext parent;
    private final long timeout;
    final Path child, directory;

    GitSubmoduleDirectory(GitProcess process, GitReadContext parent, GitPath path, String name, long timeout)
            throws IOException, InterruptedException {
        this.process=process;this.parent=parent;this.timeout=timeout;child=GitWorkingFiles.path(parent,path);
        Path modules=gitPath(parent.query(true,"rev-parse","--path-format=absolute","--git-path","modules"));
        directory=modules.resolve(name).normalize();
        if(!modules.startsWith(parent.gitDirectory())||!directory.startsWith(modules)||directory.equals(modules))
            throw GitReadContext.invalid("Unsafe submodule administration name or directory");
        requirePhysical();
    }
    private static Path gitPath(byte[] raw) throws IOException {
        if(raw.length<2||raw[raw.length-1]!='\n')throw GitReadContext.invalid("Invalid submodule administration path");
        Path path=Path.of(GitReadContext.utf8(Arrays.copyOf(raw,raw.length-1)));
        if(!path.isAbsolute())throw GitReadContext.invalid("Submodule administration needs an absolute path");
        return path.normalize();
    }
    private void requirePhysical() throws IOException {
        for(Path path=directory;path!=null&&path.startsWith(parent.gitDirectory());path=path.getParent()){
            if(Files.exists(path,LinkOption.NOFOLLOW_LINKS)&&!Files.isDirectory(path,LinkOption.NOFOLLOW_LINKS))
                throw GitReadContext.invalid("Submodule administration cannot traverse links or non-directory entries");
            if(!path.equals(directory)&&!path.equals(parent.gitDirectory())
                &&Files.exists(path.resolve("HEAD"),LinkOption.NOFOLLOW_LINKS)
                &&(Files.exists(path.resolve("objects"),LinkOption.NOFOLLOW_LINKS)||Files.exists(path.resolve("commondir"),LinkOption.NOFOLLOW_LINKS)))
                throw GitReadContext.invalid("Submodule administration cannot be nested inside another Git repository");
        }
    }
    State inspect() throws IOException, InterruptedException {
        requirePhysical();
        if(!Files.exists(directory,LinkOption.NOFOLLOW_LINKS))return new State(false,"absent",Set.of(),false,false,false,"");
        Object key=Files.readAttributes(directory,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS).fileKey();
        // Only metadata is inspected here. A deinitialized worktree may not exist;
        // no status or file capture may interpret the superproject as the child.
        var metadata=new GitReadContext(process,timeout,new RepositorySnapshot.Location(
            parent.root().toUri().toString(),directory.toUri().toString(),directory.toUri().toString()),parent.cancelled);
        if(!gitPath(metadata.query(true,"rev-parse","--path-format=absolute","--git-common-dir")).toRealPath().equals(directory.toRealPath()))
            throw GitReadContext.invalid("Submodule administration points to another repository's shared store");
        var operation=GitMerge.metadata(metadata);
        var refs=GitChangeState.Refs.capture(metadata);
        var index=GitChangeState.Index.capture(metadata);
        boolean staged;
        if(refs.head().objectId().isEmpty())staged=!index.entries().isEmpty();
        else {
            var diff=metadata.run(true,"diff-index","--cached","--quiet","--no-ext-diff",refs.head().objectId(),"--");
            if(diff.exitCode()!=0&&diff.exitCode()!=1)GitChangeSandbox.require(diff,"Cannot inspect the retained submodule index");
            staged=diff.exitCode()==1;
        }
        var locks=new TreeSet<String>();
        var names=new ArrayList<>(List.of("index.lock","HEAD.lock","packed-refs.lock","config.lock","shallow.lock"));
        if(refs.head().kind()==RepositorySnapshot.HeadKind.BRANCH)names.add("refs/heads/"+refs.head().name()+".lock");
        for(String name:names)if(Files.exists(directory.resolve(name),LinkOption.NOFOLLOW_LINKS))locks.add(name);
        boolean pending=Files.exists(directory.resolve("tuink/checkout-pending"),LinkOption.NOFOLLOW_LINKS);
        String version=GitLocalOperation.hash(key+"|"+index.fingerprint()+"|"
            +new TreeMap<>(refs.entries())+"|"+refs.head()+"|"+GitLocalOperation.config(metadata)+"|"
            +GitLocalOperation.hash(operation.toString())+"|"+metadata.historyVersion()+"|"+pending);
        String worktree=value(metadata,"core.worktree",false),bare=value(metadata,"core.bare",true);
        requirePhysical();
        if(!Objects.equals(key,Files.readAttributes(directory,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS).fileKey()))
            throw GitReadContext.changed("Submodule administration changed while reading");
        boolean active=staged||operation.keySet().stream().anyMatch(ACTIVE::contains)
            ||index.entries().entrySet().stream().anyMatch(entry->entry.getKey().stage()!=0||entry.getValue().flags()!=0);
        return new State(true,version,locks,active,pending,bare.equals("true"),worktree);
    }
    private static String value(GitReadContext read,String name,boolean bool) throws IOException,InterruptedException {
        var args=new ArrayList<>(List.of("config","--null"));if(bool)args.add("--type=bool");else args.add("--path");args.addAll(List.of("--get",name));
        var result=read.run(true,args.toArray(String[]::new));if(result.exitCode()==1)return "";
        GitChangeSandbox.require(result,"Cannot read retained submodule configuration");
        String value=GitReadContext.utf8(result.stdout());
        if(!value.endsWith("\0"))throw GitReadContext.invalid("Invalid retained submodule configuration");
        return value.substring(0,value.length()-1);
    }
    void requireAttachable(State state,boolean indexLease) throws IOException {
        if(!state.present())return;
        if(state.pending())throw GitReadContext.changed("Submodule checkout needs recovery before initialization");
        if(state.active())throw GitReadContext.invalid("Retained submodule has an unfinished operation or staged/special index entries; resolve them before initialization");
        if(state.locks().stream().anyMatch(name->!indexLease||!name.equals("index.lock")))
            throw GitReadContext.changed("Submodule administration is locked; wait before initialization");
        if(state.bare())throw GitReadContext.invalid("Retained submodule administration is bare");
        if(!state.worktree().isEmpty()&&!physicalDestination(directory.resolve(state.worktree())).equals(physicalDestination(child)))
            throw GitReadContext.invalid("Submodule administration is bound to a different working directory");
    }
    private static Path physicalDestination(Path path) throws IOException {
        var suffix=new ArrayDeque<Path>();
        while(!Files.exists(path,LinkOption.NOFOLLOW_LINKS)){suffix.addFirst(path.getFileName());path=path.getParent();}
        path=path.toRealPath();for(Path name:suffix)path=path.resolve(name);return path.normalize();
    }
    void requireCurrent(State expected,boolean indexLease) throws IOException,InterruptedException {
        var current=inspect();requireAttachable(current,indexLease);
        var locks=new HashSet<>(current.locks());if(indexLease)locks.remove("index.lock");
        if(!expected.version().equals(current.version())||!expected.locks().equals(locks))
            throw GitReadContext.changed("Retained submodule state changed after Review; prepare initialization again");
    }
    GitReadContext attach(State expected,long deadline,BooleanSupplier stop) throws IOException,InterruptedException {
        requireCurrent(expected,false);Files.createDirectories(child);emptyChild();
        Files.writeString(child.resolve(".git"),gitFile(),StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE);
        GitChangeJournal.forceFile(child.resolve(".git"));GitChangeJournal.forceDirectory(child);
        var read=reader(deadline,stop);read.verifyLocation();return read;
    }
    GitReadContext reader(long deadline,BooleanSupplier stop) {
        return new GitReadContext(process,deadline-System.nanoTime(),new RepositorySnapshot.Location(
            child.toUri().toString(),directory.toUri().toString(),directory.toUri().toString()),stop);
    }
    private String gitFile() { return "gitdir: "+relative(child,directory)+"\n"; }
    private static String relative(Path from,Path to) {
        return Objects.equals(from.getRoot(),to.getRoot())?from.relativize(to).toString():to.toString();
    }
    void emptyChild() throws IOException {
        if(!Files.isDirectory(child,LinkOption.NOFOLLOW_LINKS))throw GitReadContext.changed("Submodule destination changed");
        try(var files=Files.list(child)){if(files.anyMatch(path->!path.getFileName().toString().equals(".git")))
            throw GitReadContext.changed("Unreviewed files appeared in the submodule destination; files retained");}
    }
    void publish(Path owned,GitOwnedDirectory.Destination destination,GitChangeJournal journal,
                 State expected,long deadline,BooleanSupplier stop) throws IOException,InterruptedException {
        requireCurrent(expected,false);
        // Publish a normal absorbed submodule layout. Retain the original store in
        // recovery, and never let native cleanup remove an inline object database.
        var missing=new ArrayDeque<Path>();
        for(Path path=directory.getParent();!Files.exists(path,LinkOption.NOFOLLOW_LINKS);path=path.getParent())missing.addFirst(path);
        for(Path path:missing)FileAccessAttributes.createPrivateDirectory(path);
        requirePhysical();var reservation=GitOwnedDirectory.reserve(directory,false);
        Path source=journal.directory.resolve("owned-administration");Files.move(owned.resolve(".git"),source,StandardCopyOption.ATOMIC_MOVE);
        GitChangeSandbox.require(process.ownedWrite(source,List.of("--git-dir="+source,"config","--local","core.worktree",relative(directory,child)),
            new byte[0],null,deadline,stop,RepositoryOperation.Monitor.NONE),"Cannot prepare the submodule working-directory binding");
        GitOwnedDirectory.publish(source,reservation,parent);
        Files.writeString(owned.resolve(".git"),gitFile(),StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE);
        GitOwnedDirectory.publish(owned,destination,parent);reader(deadline,stop).verifyLocation();
        GitOwnedDirectory.refreshIndex(process,child,deadline,stop);
    }
}
