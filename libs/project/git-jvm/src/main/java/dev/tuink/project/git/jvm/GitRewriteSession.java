package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryRewrite.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.*;
import java.util.*;

/** Private editor input survives a native sequencer pause; no source text is stored here. */
final class GitRewriteSession {
    private static final String POINTER="tuink-rewrite-session";
    final Path git, directory;
    private final Properties identity;
    private GitRewriteSession(Path git,Path directory,Properties identity) { this.git=git;this.directory=directory;this.identity=identity; }

    static GitRewriteSession load(Path git) throws IOException {
        Path pointer=git.resolve(POINTER);
        if(!Files.exists(pointer,LinkOption.NOFOLLOW_LINKS))return null;
        var props=properties(pointer);String name=props.getProperty("directory","");
        if(!props.getProperty("schema","").equals("1")||!name.matches("tuink-rewrite-[A-Za-z0-9._-]+"))throw GitReadContext.invalid("Invalid TUInk replay state; inspect "+POINTER);
        Path directory=git.resolve(name);
        if(!Files.isDirectory(directory,LinkOption.NOFOLLOW_LINKS)||Files.isSymbolicLink(directory))throw GitReadContext.invalid("TUInk replay editor directory is unavailable");
        var session=new GitRewriteSession(git,directory,props);session.version();return session;
    }
    void verify(RepositoryMerge.State state) throws IOException {
        if(!state.originalHead().equals(identity.getProperty("head"))||!state.originalRef().equals(identity.getProperty("ref"))
            ||state.kind()==RepositoryMerge.Kind.REBASE&&!state.onto().equals(identity.getProperty("onto")))
            throw GitReadContext.changed("The saved TUInk plan belongs to another native operation");
    }
    boolean managed() { return Boolean.parseBoolean(identity.getProperty("managed")); }
    void preserveMerges(String upstream)throws IOException{identity.setProperty("preserve-upstream",upstream);store(git.resolve(POINTER),identity);}
    String preserveUpstream(){return identity.getProperty("preserve-upstream","");}
    String originalHead(){return identity.getProperty("head","");}
    String onto(){return identity.getProperty("onto","");}
    String version() throws IOException {
        try {
            var digest=MessageDigest.getInstance("SHA-256");digest.update(bytes(git.resolve(POINTER)));
            var paths=files();long total=0;
            for(var path:paths) { var data=bytes(path);total+=data.length;if(total>16L*1024*1024)throw GitReadContext.invalid("Replay editor inputs exceed 16 MiB");digest.update(path.getFileName().toString().getBytes(StandardCharsets.UTF_8));digest.update((byte)0);digest.update(data); }
            return HexFormat.of().formatHex(digest.digest());
        } catch(NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
    private List<Path> files() throws IOException {
        try(var stream=Files.list(directory)) {
            var paths=stream.sorted().toList();if(paths.size()>1000)throw GitReadContext.invalid("Too many replay editor inputs");
            for(var path:paths)if(!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)||Files.isSymbolicLink(path))throw GitReadContext.invalid("Replay editor inputs must be regular files");
            return paths;
        }
    }
    static String key(Path git,RepositoryMerge.Kind kind) throws IOException {
        if(kind==RepositoryMerge.Kind.REBASE) {
            Path done=git.resolve("rebase-merge/done");if(!Files.exists(done))throw GitReadContext.invalid("Only the native merge Rebase backend supports message editing");
            String last="";for(String line:new String(bytes(done),StandardCharsets.UTF_8).lines().toList())if(!line.isBlank()&&!line.startsWith("#"))last=line;
            String[] fields=last.strip().split("\\s+");if(fields.length<2)throw GitReadContext.invalid("No pending replay step");
            String command=switch(fields[0]) {case "p"->"pick";case "r"->"reword";case "s"->"squash";case "f"->"fixup";default->fields[0];};
            for(int i=1;i<fields.length;i++)if(fields[i].matches("[0-9a-f]{7,64}"))return command+" "+fields[i];
            throw GitReadContext.invalid("The pending replay step has no commit identity");
        }
        String name=kind==RepositoryMerge.Kind.CHERRY_PICK?"CHERRY_PICK_HEAD":kind==RepositoryMerge.Kind.REVERT?"REVERT_HEAD":"";
        if(name.isEmpty())throw GitReadContext.invalid("This operation does not use a replay message");
        String oid=new String(bytes(git.resolve(name)),StandardCharsets.UTF_8).strip();
        if(!oid.matches("[0-9a-f]{40}|[0-9a-f]{64}"))throw GitReadContext.invalid("Pending commit is unavailable");
        return name+" "+oid;
    }
    String message(String key,String fallback) throws IOException {
        String override=new String(bytes(directory.resolve("override-key")),StandardCharsets.UTF_8).strip();
        if(override.equals(key))return new String(bytes(directory.resolve("override-message")),StandardCharsets.UTF_8);
        String file=properties(directory.resolve("messages.properties")).getProperty(key);
        if(file==null)return fallback;
        if(!file.matches("message-[0-9]+"))throw GitReadContext.invalid("Invalid replay message entry");
        return new String(bytes(directory.resolve(file)),StandardCharsets.UTF_8);
    }
    void override(String key,String message) throws IOException {
        write(directory.resolve("override-key"),key+"\n");write(directory.resolve("override-message"),message);
    }
    String editor() { return "sh "+quote(directory.resolve("editor.sh").toString()); }
    String sequenceEditor() { return "sh "+quote(directory.resolve("sequence.sh").toString()); }

    static Map<String,String> messages(List<Step> steps) throws IOException {
        var messages=new LinkedHashMap<String,String>();String combined="";boolean squash=false;
        for(var step:steps) {
            if(step.action()==Action.DROP)continue;
            if(step.action()==Action.PICK||step.action()==Action.REWORD){combined=step.action()==Action.REWORD?step.message():step.commit().message();squash=false;}
            if(step.action()==Action.SQUASH){combined=step.message().isBlank()?combined.stripTrailing()+"\n\n"+step.commit().message():step.message();squash=true;}
            if(step.action()==Action.REWORD||(step.action()==Action.SQUASH||step.action()==Action.FIXUP)&&squash){
                if(combined.getBytes(StandardCharsets.UTF_8).length>64*1024)throw GitReadContext.invalid("Combined replay message exceeds 64 KiB");
                messages.put(step.action().command()+" "+step.commit().objectId(),combined);
            }
        }
        return messages;
    }
    static GitRewriteSession create(Path git,RepositoryMerge.State before,String onto,List<Step> steps,boolean managed) throws IOException {
        var previous=load(git);
        if(previous!=null) {
            if(before.active())throw GitReadContext.invalid("A replay editor session already exists");
            previous.cleanup();
        }
        Path dir=Files.createTempDirectory(git,"tuink-rewrite-",PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
        var props=new Properties();props.setProperty("schema","1");props.setProperty("directory",dir.getFileName().toString());
        props.setProperty("head",before.active()?before.originalHead():before.snapshot().head().objectId());
        props.setProperty("ref",before.active()?before.originalRef():before.snapshot().head().kind()==RepositorySnapshot.HeadKind.BRANCH?"refs/heads/"+before.snapshot().head().name():"");
        props.setProperty("onto",onto);props.setProperty("managed",Boolean.toString(managed));
        var session=new GitRewriteSession(git,dir,props);boolean published=false;
        try {
            var messages=messages(steps);var todo=new StringBuilder();
            for(var step:steps)todo.append(step.action().command()).append(' ').append(step.commit().objectId()).append('\n');
            if(steps.isEmpty())todo.append("noop\n");
            write(dir.resolve("todo"),todo.toString());write(dir.resolve("override-key"),"");write(dir.resolve("override-message"),"");
            var map=new Properties();int index=0;
            for(var entry:messages.entrySet()) {String name="message-"+(index++);map.setProperty(entry.getKey(),name);write(dir.resolve(name),entry.getValue());}
            store(dir.resolve("messages.properties"),map);
            String done=quote(git.resolve("rebase-merge/done").toString());
            var shell=new StringBuilder("#!/bin/sh\nset -eu\ntarget=$1\nkey=''\n");
            shell.append("if [ -f ").append(done).append(" ]; then\n  line=''\n  while IFS= read -r row || [ -n \"$row\" ]; do\n    case \"$row\" in ''|'#'*) ;; *) line=$row ;; esac\n  done < ").append(done)
                .append("\n  command=${line%% *}\n  rest=${line#* }\n  case \"$command\" in p) command=pick;; r) command=reword;; s) command=squash;; f) command=fixup;; esac\n  case \"$rest\" in '-C '*|'-c '*) rest=${rest#* };; esac\n  oid=${rest%% *}\n  key=\"$command $oid\"\n");
            for(String name:List.of("CHERRY_PICK_HEAD","REVERT_HEAD"))shell.append("elif [ -f ").append(quote(git.resolve(name).toString())).append(" ]; then\n  IFS= read -r oid < ").append(quote(git.resolve(name).toString())).append("\n  key=\"").append(name).append(" $oid\"\n");
            shell.append("fi\noverride=''\nIFS= read -r override < ").append(quote(dir.resolve("override-key").toString())).append(" || :\nif [ -n \"$key\" ] && [ \"$key\" = \"$override\" ]; then\n  cat ").append(quote(dir.resolve("override-message").toString())).append(" > \"$target\"\n  exit 0\nfi\ncase \"$key\" in\n");
            for(var entry:map.entrySet())shell.append("  ").append(quote((String)entry.getKey())).append(") cat ").append(quote(dir.resolve((String)entry.getValue()).toString())).append(" > \"$target\" ;;\n");
            shell.append("  *) printf '%s\\n' 'TUInk: review the pending commit message with Continue' >&2; exit 1 ;;\nesac\n");
            write(dir.resolve("editor.sh"),shell.toString());
            write(dir.resolve("sequence.sh"),"#!/bin/sh\nset -eu\ncat "+quote(dir.resolve("todo").toString())+" > \"$1\"\n");
            store(git.resolve(POINTER),props);published=true;return session;
        } finally {
            if(!published) {try(var paths=Files.list(dir)){for(var path:paths.toList())Files.deleteIfExists(path);}Files.deleteIfExists(dir);}
        }
    }
    void cleanup() throws IOException {
        var current=load(git);if(current==null||!current.directory.equals(directory))return;
        Files.delete(git.resolve(POINTER));for(var path:files())Files.delete(path);Files.delete(directory);
    }
    private static byte[] bytes(Path path) throws IOException {
        if(!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)||Files.isSymbolicLink(path)||Files.size(path)>128*1024)throw GitReadContext.invalid("Replay metadata is unavailable or exceeds 128 KiB: "+path.getFileName());
        return Files.readAllBytes(path);
    }
    private static Properties properties(Path path) throws IOException {var props=new Properties();props.load(new ByteArrayInputStream(bytes(path)));return props;}
    private static void store(Path path,Properties properties) throws IOException {var data=new ByteArrayOutputStream();properties.store(data,"TUInk native replay");write(path,data.toByteArray());}
    private static void write(Path path,String value) throws IOException {write(path,value.getBytes(StandardCharsets.UTF_8));}
    private static void write(Path path,byte[] value) throws IOException {
        if(Files.exists(path,LinkOption.NOFOLLOW_LINKS)&&(!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)||Files.isSymbolicLink(path)))throw GitReadContext.invalid("Unsafe replay editor path");
        Files.write(path,value);Files.setPosixFilePermissions(path,PosixFilePermissions.fromString("rw-------"));
    }
    private static String quote(String value) {return "'"+value.replace("'","'\\''")+"'";}
}
