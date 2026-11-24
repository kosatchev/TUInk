package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import com.github.openjson.*;
import java.io.*;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Durable private recovery data. It is never pushed as a Git ref and is not automatically pruned. */
final class GitChangeJournal {
    final Path directory;
    private final JSONObject manifest;
    private GitChangeJournal(Path directory,JSONObject manifest){this.directory=directory;this.manifest=manifest;}
    static GitChangeJournal nativeCheckout(GitReadContext read,String label)throws IOException {
        Path store=store(read),directory=Files.createDirectory(store.resolve(UUID.randomUUID().toString()));privateDirectory(directory);
        var journal=new GitChangeJournal(directory,new JSONObject().put("format",2).put("protocol","native-checkout")
            .put("operation",label).put("worktree",read.location().workTree()).put("gitDirectory",read.location().gitDirectory())
            .put("commonDirectory",read.location().commonDirectory()));
        Files.createDirectory(directory.resolve("displaced"));journal.state("PREPARING");
        forceDirectory(store);forceDirectory(store.getParent());forceDirectory(read.gitDirectory());return journal;
    }
    static Path store(GitReadContext read)throws IOException {
        Path store=read.gitDirectory().resolve("tuink/operations");
        for(Path p=store;p!=null&&!p.equals(read.gitDirectory());p=p.getParent())if(Files.isSymbolicLink(p))throw GitReadContext.invalid("Recovery storage traverses a symbolic link");
        Files.createDirectories(store);privateDirectory(store);long size=0;int count=0;
        try(var walk=Files.walk(store)){var it=walk.iterator();while(it.hasNext()){Path p=it.next();if(++count>100_000)throw GitReadContext.invalid("Recovery store needs explicit cleanup before another operation");size+=Files.readAttributes(p,java.nio.file.attribute.BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS).size();if(size>1024L*1024*1024)throw GitReadContext.invalid("Recovery store exceeds 1 GiB; review and remove obsolete operation records");}}
        return store;
    }
    void files(String phase,GitChangeState.FilesState files)throws IOException {
        var rows=new JSONArray();var parents=new HashSet<Path>();for(var item:files.entries().entrySet()){
            var file=item.getValue();var row=new JSONObject().put("path",Base64.getEncoder().encodeToString(item.getKey().bytes()))
                .put("kind",file.identity().kind().name()).put("executable",file.identity().executable());
            if(file.artifact()!=null){row.put("artifact",directory.relativize(file.artifact()).toString());if(file.identity().kind()==GitChangeState.Kind.FILE)forceFile(file.artifact());parents.add(file.artifact().getParent());}rows.put(row);
        }for(Path parent:parents)forceDirectory(parent);manifest.put(phase,rows);
    }
    void references(String phase,GitChangeState.Refs value){manifest.put("refs"+phase,refs(value));manifest.put("head"+phase,head(value.head()));}
    void directories(Map<Path,Path> paths) throws IOException {
        var entries = new JSONArray();
        for (var entry : paths.entrySet()) entries.put(new JSONObject().put("original", entry.getKey().toUri().toString())
            .put("artifact", directory.relativize(entry.getValue()).toString()));
        manifest.put("retiredDirectories", entries); state("PREPARED");
    }
    void metadata(String phase,Map<String,byte[]> files)throws IOException {manifest.put("metadata"+phase,copyMetadata(files,directory.resolve("metadata-"+phase)));}
    void displaced(List<GitPath> paths){var rows=new JSONArray();int number=0;for(var path:paths)rows.put(new JSONObject().put("path",Base64.getEncoder().encodeToString(path.bytes())).put("artifact",Integer.toString(number++)));manifest.put("displaced",rows);}
    static GitChangeJournal create(GitProcess process,GitReadContext read,GitPreparedChange prepared,String label,String stashObject,long deadline,BooleanSupplier stop)throws IOException,InterruptedException {
        Path store=store(read);
        // Atomic displacement must be possible before any ref or working file is published.
        var storeFilesystem=Files.getFileStore(store);
        for(var path:GitChangeExecutor.changedPaths(prepared)){
            var before=prepared.before.files().get(path);
            Path target=GitWorkingFiles.path(read,path),parent=target.getParent();
            while(!Files.isDirectory(parent,LinkOption.NOFOLLOW_LINKS)&&!parent.equals(read.root()))parent=parent.getParent();
            if(!Files.isWritable(parent))throw GitReadContext.invalid("Working path parent is not writable; publication refused before changing refs");
            if(before.kind()==GitChangeState.Kind.FILE||before.kind()==GitChangeState.Kind.LINK){
                if(!Files.getFileStore(target.getParent()).equals(storeFilesystem))throw GitReadContext.invalid("Atomic recovery across worktree and gitdir filesystems is unavailable; use native Git");
            }
            if((before.kind()==GitChangeState.Kind.FILE||before.kind()==GitChangeState.Kind.DIRECTORY)&&!Files.getFileStore(target).equals(Files.getFileStore(target.getParent())))throw GitReadContext.invalid("A mount point cannot be displaced safely; use native Git");
        }
        Path directory=Files.createDirectory(store.resolve(prepared.id()));privateDirectory(directory);
        var manifest=new JSONObject().put("format",1).put("id",prepared.id()).put("operation",label).put("state","PREPARING")
            .put("worktree",read.location().workTree()).put("gitDirectory",read.location().gitDirectory()).put("commonDirectory",read.location().commonDirectory())
            .put("headBefore",head(prepared.before.refs().head())).put("headExpected",head(prepared.expected.refs().head()))
            .put("refsBefore",refs(prepared.before.refs())).put("refsExpected",refs(prepared.expected.refs()))
            .put("indexWasAbsent",!Files.exists(read.gitDirectory().resolve("index"),LinkOption.NOFOLLOW_LINKS)).put("stash",stashObject);
        var journal=new GitChangeJournal(directory,manifest);
        try {
            Set<GitPath> recoveryPaths=prepared.runsHooks()?prepared.before.files().keySet():new HashSet<>(prepared.scope);
            manifest.put("before",copyFiles(read,prepared.originalFiles,directory.resolve("before"),recoveryPaths));
            manifest.put("expected",copyFiles(read,prepared.resultFiles,directory.resolve("expected"),recoveryPaths));
            copy(prepared.beforeIndex,directory.resolve("before.index"));copy(prepared.index,directory.resolve("expected.index"));
            journal.saveIndexObjects(process,read,prepared,deadline,stop);
            Files.createDirectory(directory.resolve("displaced"));
            var displaced=new JSONArray();int number=0;
            for(var path:GitChangeExecutor.changedPaths(prepared))displaced.put(new JSONObject().put("path",Base64.getEncoder().encodeToString(path.bytes())).put("artifact",Integer.toString(number++)));
            manifest.put("displaced",displaced);
            if(prepared.finalization!=null){
                manifest.put("metadataBefore",copyMetadata(prepared.finalization.before,directory.resolve("metadata-before")));
                manifest.put("metadataExpected",copyMetadata(prepared.finalization.after,directory.resolve("metadata-expected")));
            }
            if(prepared.headChange!=null){
                manifest.put("headMetadataBefore",copyMetadata(prepared.headChange.before,directory.resolve("head-metadata-before")));
                manifest.put("headMetadataExpected",copyMetadata(prepared.headChange.after,directory.resolve("head-metadata-expected")));
            }
            if(!stashObject.isEmpty())journal.saveStash(read,stashObject,new HashSet<>(prepared.scope));
            journal.state("PREPARED");forceDirectory(store);forceDirectory(store.getParent());forceDirectory(read.gitDirectory());return journal;
        }catch(IOException|InterruptedException|RuntimeException failure){try{journal.state("INCOMPLETE");}catch(IOException journalFailure){failure.addSuppressed(journalFailure);}throw failure;}
    }
    private void saveIndexObjects(GitProcess process,GitReadContext read,GitPreparedChange prepared,long deadline,BooleanSupplier stop)throws IOException,InterruptedException {
        var objects=new TreeSet<String>();for(var index:List.of(prepared.before.index(),prepared.expected.index()))for(var object:index.blobs())objects.add(object.value());
        byte[] input=(String.join("\n",objects)+(objects.isEmpty()?"":"\n")).getBytes(StandardCharsets.US_ASCII);
        var isolated=process.isolated(Path.of(java.net.URI.create(read.location().commonDirectory())).resolve("objects"));
        var prefix=List.of("--git-dir="+prepared.objects.getParent(),"--no-replace-objects");
        var args=new ArrayList<>(prefix);args.addAll(List.of("cat-file","--batch-check=%(objectname) %(objecttype) %(objectsize)"));
        var sizes=isolated.readInput(prepared.directory,args,input,deadline,stop);GitChangeSandbox.require(sizes,"Cannot preserve canonical index objects");long total=0;int count=0;
        for(String line:GitReadContext.utf8(sizes.stdout()).lines().toList()){
            String[] fields=line.split(" ");if(fields.length!=3||!objects.contains(fields[0])||!fields[1].equals("blob"))throw GitReadContext.invalid("Recovery index refers to an unavailable blob");
            try{long bytes=Long.parseLong(fields[2]);if(bytes<0||bytes>GitChangeState.MAX_FILE||(total+=bytes)>GitChangeState.MAX_TOTAL)throw GitReadContext.invalid("Canonical index recovery exceeds its byte limit");}
            catch(NumberFormatException malformed){throw GitReadContext.invalid("Invalid canonical index object size");}count++;
        }
        if(count!=objects.size())throw GitReadContext.invalid("Incomplete canonical index recovery objects");
        Path pack=directory.resolve("index-objects.pack");args=new ArrayList<>(prefix);args.addAll(List.of("pack-objects","--stdout","--no-reuse-delta"));
        try(var output=Files.newOutputStream(pack,StandardOpenOption.CREATE_NEW)){
            GitChangeSandbox.require(isolated.runToInput(prepared.directory,args,input,deadline,stop,output,GitChangeState.MAX_TOTAL),"Cannot archive canonical index objects");
        }
        forceFile(pack);manifest.put("indexObjects","index-objects.pack").put("indexObjectCount",count).put("indexObjectBytes",total);
    }
    private static JSONObject head(RepositorySnapshot.Head head){return new JSONObject().put("kind",head.kind().name()).put("name",head.name()).put("object",head.objectId());}
    private static JSONObject refs(GitChangeState.Refs refs){var out=new JSONObject();refs.entries().forEach((name,ref)->out.put(name,new JSONObject().put("object",ref.object().value()).put("symbolic",ref.symbolic())));return out;}
    private static JSONArray copyMetadata(Map<String,byte[]> files,Path root)throws IOException {
        Files.createDirectory(root);var entries=new JSONArray();int number=0;
        for(var entry:files.entrySet()){
            var row=new JSONObject().put("path",entry.getKey()).put("absent",entry.getValue()==null);
            if(entry.getValue()!=null){String artifact=Integer.toString(number);Files.write(root.resolve(artifact),entry.getValue(),StandardOpenOption.CREATE_NEW);forceFile(root.resolve(artifact));row.put("artifact",artifact);}
            entries.put(row);number++;
        }
        forceDirectory(root);return entries;
    }
    private static JSONArray copyFiles(GitReadContext read,GitChangeState.FilesState state,Path root,Set<GitPath> paths)throws IOException,InterruptedException {
        Files.createDirectory(root);var entries=new JSONArray();int number=0;
        for(var item:state.entries().entrySet()){
            if(!paths.contains(item.getKey()))continue;
            read.check();var value=item.getValue();var id=value.identity();String artifact=Integer.toString(number++);
            var row=new JSONObject().put("path",Base64.getEncoder().encodeToString(item.getKey().bytes())).put("kind",id.kind().name()).put("executable",id.executable());
            if(value.artifact()!=null){Path target=root.resolve(artifact);Files.copy(value.artifact(),target,LinkOption.NOFOLLOW_LINKS,StandardCopyOption.COPY_ATTRIBUTES);
                if(!id.equals(GitChangeState.identity(target,read)))throw GitReadContext.changed("Recovery file differs from the captured data");
                if(id.kind()==GitChangeState.Kind.FILE)forceFile(target);row.put("artifact",artifact);
            }
            entries.put(row);
        }
        forceDirectory(root);return entries;
    }
    private void saveStash(GitReadContext read,String object,Set<GitPath> selected)throws IOException,InterruptedException {
        var parents=GitHistoryRecords.parents(read.object("commit",object,128*1024));
        if(parents.size()<2||parents.size()>3)throw GitReadContext.invalid("Recovery needs a supported stash object");
        var trees=new LinkedHashMap<String,String>();trees.put("base",parents.get(0));trees.put("index",parents.get(1));trees.put("working",object);if(parents.size()==3)trees.put("untracked",parents.get(2));
        Path blobs=Files.createDirectory(directory.resolve("saved-blobs"));var saved=new JSONArray();long total=0;
        for(var tree:trees.entrySet()){
            byte[] raw=read.query(true,"ls-tree","-r","-z",tree.getValue());int at=0;
            for(int end=0;end<raw.length;end++)if(raw[end]==0){
                int tab=at;while(tab<end&&raw[tab]!='\t')tab++;if(tab==end)throw GitReadContext.invalid("Invalid recovery tree");
                String[] fields=new String(raw,at,tab-at,StandardCharsets.US_ASCII).split(" ");var name=new GitPath(Arrays.copyOfRange(raw,tab+1,end));at=end+1;
                if(!selected.contains(name))continue;
                if(fields.length!=3||!fields[1].equals("blob"))throw GitReadContext.invalid("Cannot preserve a non-blob stash path");
                Path target=blobs.resolve(fields[2]);
                if(!Files.exists(target)){
                    byte[] data=read.object("blob",fields[2],GitChangeState.MAX_FILE);if((total+=data.length)>GitChangeState.MAX_TOTAL)throw GitReadContext.invalid("Saved stash recovery data exceeds 256 MiB");
                    Files.write(target,data,StandardOpenOption.CREATE_NEW);forceFile(target);
                }
                saved.put(new JSONObject().put("part",tree.getKey()).put("path",Base64.getEncoder().encodeToString(name.bytes())).put("mode",fields[0]).put("object",fields[2]));
            }
            if(at!=raw.length)throw GitReadContext.invalid("Incomplete recovery tree");
        }
        manifest.put("saved",saved);forceDirectory(blobs);
    }
    void state(String state)throws IOException {
        manifest.put("state",state);Path next=directory.resolve("manifest.next");
        Files.writeString(next,manifest.toString(2)+"\n",StandardCharsets.UTF_8,StandardOpenOption.CREATE,StandardOpenOption.TRUNCATE_EXISTING);forceFile(next);
        Files.move(next,directory.resolve("manifest.json"),StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);forceDirectory(directory);
    }
    Path displaced(int number){return directory.resolve("displaced").resolve(Integer.toString(number));}
    static void copy(Path from,Path to)throws IOException {Files.copy(from,to,StandardCopyOption.COPY_ATTRIBUTES);forceFile(to);}
    static void forceFile(Path file)throws IOException {try(var channel=FileChannel.open(file,StandardOpenOption.READ)){channel.force(true);}}
    static void forceDirectory(Path path)throws IOException {try(var channel=FileChannel.open(path,StandardOpenOption.READ)){channel.force(true);}catch(UnsupportedOperationException unsupported){throw GitReadContext.invalid("Recovery journal durability is unavailable on this filesystem");}}
    private static void privateDirectory(Path path)throws IOException {if(Files.getFileStore(path).supportsFileAttributeView("posix"))Files.setPosixFilePermissions(path,PosixFilePermissions.fromString("rwx------"));}
}
