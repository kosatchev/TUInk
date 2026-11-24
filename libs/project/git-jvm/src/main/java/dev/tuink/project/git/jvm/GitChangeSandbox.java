package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/** An independent gitdir/worktree/object store. Native Git computes artifacts; no original ref or file is writable by its built-ins. */
final class GitChangeSandbox implements AutoCloseable {
    final Path directory,root,git;
    final GitProcess process;
    final GitReadContext read;
    private final GitReadContext source;
    private final long timeout;
    record Environment(String config,String attributes,String hooks,String history,Set<String> executableHooks) {
        Environment {executableHooks=Collections.unmodifiableSet(new TreeSet<>(executableHooks));}
    }
    final Environment environment;
    boolean branchConditionalConfiguration;
    GitChangeSandbox(GitProcess original,GitReadContext source,Collection<GitPath> paths,GitChangeState.FilesState files,
                     GitChangeState.Refs refs,long timeout)throws IOException,InterruptedException {
        this.source=source;this.timeout=timeout;directory=Files.createTempDirectory("tuink-change-");root=Files.createDirectory(directory.resolve("work"));git=root.resolve(".git");
        process=original.isolated(Path.of(java.net.URI.create(source.location().commonDirectory())).resolve("objects"));
        var location=new RepositorySnapshot.Location(root.toUri().toString(),git.toUri().toString(),git.toUri().toString());
        read=new GitReadContext(process,timeout,location,source.cancelled,source.limits);
        try {
            environment=environment(source,paths);
            var storage=source.run(true,"config","--get","extensions.refStorage");
            if(storage.exitCode()!=1&&(storage.exitCode()!=0||!GitReadContext.utf8(storage.stdout()).strip().equals("files")))throw GitReadContext.invalid("Prepared local changes need the files reference backend; use native Git");
            String format=GitReadContext.utf8(source.query(true,"rev-parse","--show-object-format")).strip();
            if(!Set.of("sha1","sha256").contains(format))throw GitReadContext.invalid("Unsupported Git object format");
            var init=process.readInput(root,List.of("init","--template=","--initial-branch=tuink-preparation","--object-format="+format),new byte[0],System.nanoTime()+timeout,source.cancelled);
            require(init,"Cannot initialize Git preparation");
            copyConfiguration(source);
            // Snapshot's nested object stores must also be able to follow our read-only alternate.
            Path alternate=Path.of(java.net.URI.create(source.location().commonDirectory())).resolve("objects");
            Files.writeString(git.resolve("objects/info/alternates"),quote(alternate.toString())+"\n",StandardCharsets.UTF_8);
            for(var item:refs.entries().entrySet())if(item.getValue().symbolic().isEmpty())command("update-ref",item.getKey(),item.getValue().object().value());
            for(var item:refs.entries().entrySet())if(!item.getValue().symbolic().isEmpty())command("symbolic-ref",item.getKey(),item.getValue().symbolic());
            if(refs.head().kind()==RepositorySnapshot.HeadKind.DETACHED)command("update-ref","--no-deref","HEAD",refs.head().objectId());
            else command("symbolic-ref","HEAD","refs/heads/"+refs.head().name());
            try(var index=new GitWorkingFiles.Snapshot(source)){Files.write(git.resolve("index"),index.indexBytes());}
            for(var item:files.entries().entrySet()){
                source.check();Path destination=GitWorkingFiles.path(read,item.getKey());var file=item.getValue();
                if(file.identity().kind()==GitChangeState.Kind.ABSENT)continue;
                Files.createDirectories(destination.getParent());
                if(file.identity().kind()==GitChangeState.Kind.DIRECTORY)Files.createDirectories(destination);
                else Files.copy(file.artifact(),destination,LinkOption.NOFOLLOW_LINKS,StandardCopyOption.COPY_ATTRIBUTES);
            }
            for(String name:List.of("ORIG_HEAD","shallow","info/grafts")){
                var path=source.run(true,"rev-parse","--path-format=absolute","--git-path",name);
                if(path.exitCode()!=0)throw GitReadContext.invalid("Cannot resolve Git preparation metadata");
                Path file=Path.of(GitReadContext.utf8(path.stdout()).replaceFirst("\n$",""));
                if(Files.exists(file,LinkOption.NOFOLLOW_LINKS)){Path target=git.resolve(name);Files.createDirectories(target.getParent());Files.write(target,GitLocalOperation.fileBytes(file,128*1024));}
            }
            // The copied index's stat cache belongs to the source worktree. Git apply --index
            // requires a cache refreshed against these copied files even when their bytes match.
            var refreshed=run(new byte[0],"update-index","--refresh");
            if(refreshed.exitCode()!=0&&refreshed.exitCode()!=1)require(refreshed,"Cannot refresh the prepared index");
            if(!environment.attributes().equals(attributes(read,paths)))throw GitReadContext.invalid("Cannot reproduce the repository attribute environment for a prepared change");
        }catch(IOException|InterruptedException|RuntimeException failure){close();throw failure;}
    }
    static Environment environment(GitReadContext read,Collection<GitPath> paths)throws IOException,InterruptedException {
        String config=GitLocalOperation.config(read),attrs=attributes(read,paths),history=read.historyVersion();
        Path hooks=hooks(read);var hash=GitChangeState.digest();var executable=new HashSet<String>();
        if(Files.isDirectory(hooks))try(var list=Files.list(hooks)){
            for(Path p:list.sorted().toList())if(!p.getFileName().toString().endsWith(".sample")&&Files.isRegularFile(p)&&Files.isExecutable(p)){
                executable.add(p.getFileName().toString());hash.update(p.getFileName().toString().getBytes(StandardCharsets.UTF_8));hash.update((byte)0);hash.update(GitLocalOperation.fileBytes(p,1024*1024));
            }
        }
        return new Environment(config,attrs,HexFormat.of().formatHex(hash.digest()),history,executable);
    }
    static Path hooks(GitReadContext read)throws IOException,InterruptedException {
        var configured=read.run(true,"config","--path","--get","core.hooksPath");
        if(configured.exitCode()==0)return read.root().resolve(GitReadContext.utf8(configured.stdout()).replaceFirst("\n$",""));
        if(configured.exitCode()!=1)throw GitReadContext.invalid("Cannot resolve Git hooks");
        Path path=Path.of(GitReadContext.utf8(read.query(true,"rev-parse","--git-path","hooks")).replaceFirst("\n$",""));return path.isAbsolute()?path:read.root().resolve(path);
    }
    static void requireStableHookFiles(GitReadContext source,GitChangeState.State before,GitChangeState.State after,Collection<GitPath> paths)throws IOException,InterruptedException {
        Path configured=hooks(source).toAbsolutePath().normalize(),existing=configured;var suffix=new ArrayDeque<Path>();
        while(!Files.exists(existing,LinkOption.NOFOLLOW_LINKS)){suffix.addFirst(existing.getFileName());existing=existing.getParent();}
        Path physical=existing.toRealPath();for(var name:suffix)physical=physical.resolve(name);
        for(var path:paths){if(Objects.equals(before.files().get(path),after.files().get(path)))continue;Path changed=GitWorkingFiles.path(source,path);
            for(var directory:List.of(configured,physical))for(String name:List.of("post-checkout","post-index-change","reference-transaction")){
                Path program=directory.resolve(name);
                if(changed.startsWith(program)||program.startsWith(changed))throw GitReadContext.invalid("Prepared operation changes executable hook inputs; use native Git");
            }
        }
    }
    static String attributes(GitReadContext read,Collection<GitPath> paths)throws IOException,InterruptedException {
        if(paths.isEmpty())return GitLocalOperation.hash(new byte[0]);
        var ordered=new TreeSet<GitPath>((a,b)->Arrays.compareUnsigned(a.bytes(),b.bytes()));ordered.addAll(paths);
        var result=read.runInput(GitWorkingFiles.paths(ordered),"check-attr","--all","-z","--stdin");
        require(result,"Cannot capture Git attributes");
        byte[] bytes=result.stdout();int at=0;var fields=new ArrayList<byte[]>();
        for(int i=0;i<bytes.length;i++)if(bytes[i]==0){fields.add(Arrays.copyOfRange(bytes,at,i));at=i+1;}
        if(at!=bytes.length||fields.size()%3!=0)throw GitReadContext.invalid("Incomplete Git attribute records");
        for(int i=0;i<fields.size();i+=3){
            String attribute=GitReadContext.utf8(fields.get(i+1)),value=GitReadContext.utf8(fields.get(i+2));
            if(attribute.equals("filter")&&!Set.of("unset","unspecified").contains(value)
                ||attribute.equals("merge")&&!Set.of("set","unset","unspecified","text","binary","union").contains(value))
                throw GitReadContext.invalid("External Git filters or merge drivers cannot be executed during preparation; use native Git with recovery data retained");
        }
        return GitLocalOperation.hash(bytes);
    }
    private void copyConfiguration(GitReadContext source)throws IOException,InterruptedException {
        byte[] bytes=source.query(true,"config","--null","--list");int at=0;
        for(int end=0;end<bytes.length;end++)if(bytes[end]==0){
            String item=GitReadContext.utf8(Arrays.copyOfRange(bytes,at,end));at=end+1;int split=item.indexOf('\n');
            String key=(split<0?item:item.substring(0,split)).toLowerCase(Locale.ROOT),value=split<0?"true":item.substring(split+1);
            if(key.startsWith("includeif.onbranch:"))branchConditionalConfiguration=true;
            if(key.equals("extensions.partialclone")||key.endsWith(".promisor")&&value.equals("true"))throw GitReadContext.invalid("Prepared Git changes do not fetch missing objects from a partial clone");
            if(key.startsWith("include.")||key.startsWith("includeif.")||key.startsWith("extensions.")||key.equals("core.repositoryformatversion")
                ||key.equals("core.worktree")||key.equals("core.bare")||key.equals("core.hookspath")||key.equals("core.attributesfile")
                ||key.startsWith("filter.")||key.startsWith("merge.")&&key.endsWith(".driver")||key.equals("diff.external")||key.startsWith("diff.")&&key.endsWith(".command"))continue;
            command("config","--local","--add",key,value);
        }
        if(at!=bytes.length)throw GitReadContext.invalid("Incomplete Git configuration");
        for(var item:Map.of("core.bare","false","core.hooksPath",directory.resolve("no-hooks").toString(),"core.fsmonitor","false","core.sparseCheckout","false","index.sparse","false","core.splitIndex","false","gc.auto","0","maintenance.auto","false","submodule.recurse","false","commit.gpgsign","false").entrySet())command("config","--local","--replace-all",item.getKey(),item.getValue());
        var configured=source.run(true,"config","--path","--get","core.attributesFile");Path global;
        if(configured.exitCode()==0)global=source.root().resolve(GitReadContext.utf8(configured.stdout()).replaceFirst("\n$",""));
        else if(configured.exitCode()==1)global=process.defaultAttributes();else throw GitReadContext.invalid("Cannot resolve Git attributes file");
        Path captured=directory.resolve("global-attributes");
        Files.write(captured,global!=null&&Files.exists(global)?GitLocalOperation.fileBytes(global,1024*1024):new byte[0]);command("config","--local","core.attributesFile",captured.toString());
        Path info=Path.of(GitReadContext.utf8(source.query(true,"rev-parse","--path-format=absolute","--git-path","info/attributes")).replaceFirst("\n$",""));
        if(Files.exists(info))Files.write(git.resolve("info/attributes"),GitLocalOperation.fileBytes(info,1024*1024));
    }
    GitProcess.Output run(byte[] input,String... args)throws IOException,InterruptedException {
        return read.runInput(input,args);
    }
    GitProcess.Output command(String... args)throws IOException,InterruptedException {var result=run(new byte[0],args);require(result,"Cannot prepare Git change");return result;}
    static void require(GitProcess.Output result,String message)throws IOException {if(result.exitCode()!=0||result.stdoutTruncated())throw GitReadContext.invalid(message+": "+GitReadContext.utf8(result.stderr()));}
    Path objects(){return git.resolve("objects");}
    private static String quote(String value){return "\""+value.replace("\\","\\\\").replace("\"","\\\"").replace("\n","\\n").replace("\r","\\r").replace("\t","\\t")+"\"";}
    @Override public void close()throws IOException {GitChangeState.remove(directory);}
}
