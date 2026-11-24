package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import static dev.tuink.project.git.RepositoryRefs.Action.*;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Local refs use Git's compare-and-swap transactions; configuration uses config.lock. */
final class GitRefs {
    private final GitProcess process;
    private final GitReadContext read;
    private final RepositoryRefs.Target target;
    private final Path root, admin, common;
    private final long deadline;
    private final BooleanSupplier cancelled;
    GitRefs(GitProcess process,RepositoryRefs.Target target,long timeout,BooleanSupplier cancelled) {
        this.process=process;this.target=target;this.cancelled=cancelled;deadline=System.nanoTime()+timeout;
        read=new GitReadContext(process,timeout,target.location(),cancelled);
        root=Path.of(URI.create(target.location().workTree()));admin=Path.of(URI.create(target.location().gitDirectory()));
        common=Path.of(URI.create(target.location().commonDirectory()));
    }
    RepositoryRefs.Preview preview() throws IOException,InterruptedException {
        requireVersion();
        verify();String upstream=upstream(target.ref()),occupied=occupied(target.ref());
        boolean merged=!target.head().objectId().isEmpty()&&read.run(true,"merge-base","--is-ancestor",target.commitId(),target.head().objectId()).exitCode()==0;
        String type="",message="";
        if(target.tag()) {
            type=GitReadContext.utf8(read.query(true,"cat-file","-t",target.objectId())).strip();
            if(type.equals("tag"))message=GitReadContext.utf8(read.object("tag",target.objectId(),1024*1024));
        }
        String config=configVersion(),index=indexVersion();verify();
        return new RepositoryRefs.Preview(target,upstream,occupied,merged,config,type,message,index);
    }
    private void verify() throws IOException,InterruptedException {
        read.verify(target.head());
        if(!target.ref().isEmpty()&&read.run(true,"symbolic-ref","-q",target.ref()).exitCode()==0)
            throw GitReadContext.changed("Selected ref became symbolic; select a direct branch or tag");
        if(target.tag()) {
            read.verifyTag(target.ref(),target.objectId());
            if(!GitReadContext.utf8(read.query(true,"rev-parse","--verify","--end-of-options",target.ref()+"^{commit}")).strip().equals(target.commitId()))
                throw GitReadContext.changed("Tag target changed");
        }
        else if(!target.ref().isEmpty())read.verifyRef(target.ref(),target.objectId());
        var commit=read.run(true,"cat-file","-e",target.commitId()+"^{commit}");
        if(commit.exitCode()!=0)throw GitReadContext.changed("Selected commit is no longer available");
    }
    String run(RepositoryRefs.Change change,RepositoryOperation.Monitor monitor) throws IOException,InterruptedException {
        requireVersion();
        verify();var action=change.action();
        if(!configVersion().equals(change.preview().configVersion()))throw GitReadContext.changed("Git configuration changed; reopen the action");
        if(change.changesFiles()&&!indexVersion().equals(change.preview().indexVersion()))throw GitReadContext.changed("Index changed; reopen Switch and review local changes");
        if((action==RENAME||action==DELETE_BRANCH||action==UPSTREAM||action==CLEAR_UPSTREAM||action==SWITCH)&&!target.local())throw GitReadContext.invalid("Select a local branch");
        if(action==TRACK&&!target.remote())throw GitReadContext.invalid("Select a remote-tracking branch");
        if(action==DELETE_TAG&&!target.tag())throw GitReadContext.invalid("Select a local tag");
        if(action==RENAME||action==DELETE_BRANCH) {
            if(action==RENAME)filesStorage();
            String worktree=occupied(target.ref());
            if(!worktree.isEmpty())throw GitReadContext.changed("Branch is checked out in "+GitPath.display(worktree)+"; switch away first");
        }
        if(action==DELETE_BRANCH&&!change.force()&&(!change.preview().merged()||read.run(true,"merge-base","--is-ancestor",target.commitId(),target.head().objectId()).exitCode()!=0))
            throw GitReadContext.invalid("Branch is not merged into HEAD; review Force delete separately");
        String name=change.name();
        if(action==NEW_BRANCH||action==TRACK||action==RENAME||action==CREATE_TAG) {
            if(!RepositoryRefs.validName(name)||read.run(true,"check-ref-format",(action==CREATE_TAG?"refs/tags/":"refs/heads/")+name).exitCode()!=0
                    ||action!=CREATE_TAG&&read.run(true,"check-ref-format","--branch",name).exitCode()!=0)
                throw GitReadContext.invalid("Invalid Git ref name");
            if(!oid((action==CREATE_TAG?"refs/tags/":"refs/heads/")+name).isEmpty())throw GitReadContext.changed("That name already exists");
        }
        if(action==SWITCH) { switchTo(target.ref(),target.objectId(),monitor);return target.objectId(); }
        if(action==CREATE_TAG) {
            if(change.signing().policy()==RepositorySigning.Policy.SIGN&&!change.annotated())throw GitReadContext.invalid("Signed tags must be annotated and have a message");
            if(change.message().indexOf('\0')>=0||change.message().getBytes(StandardCharsets.UTF_8).length>65536||change.annotated()&&change.message().isBlank())
                throw GitReadContext.invalid("Annotated tags need a message of at most 64 KiB");
            // The source ref cannot move while Git creates the tag object/ref. Native Git handles signing.
            try(var lease=lease(target.ref())) {
                verify();var args=new ArrayList<String>(List.of("tag"));
                args.addAll(change.annotated()?List.of("--annotate","--file=-"):List.of("--no-sign"));
                if(change.signing().policy()==RepositorySigning.Policy.SIGN){args.add("--sign");if(!change.signing().key().isBlank())args.add("--local-user="+change.signing().key());}
                if(change.signing().policy()==RepositorySigning.Policy.UNSIGNED)args.add("--no-sign");
                args.addAll(List.of("--",name,target.commitId()));
                command(args,change.annotated()?change.message().getBytes(StandardCharsets.UTF_8):new byte[0],monitor);
            }
            return oid("refs/tags/"+name);
        }
        boolean configChange=action==RENAME||action==DELETE_BRANCH||action==UPSTREAM||action==CLEAR_UPSTREAM||action==TRACK;
        byte[] reflog=action==RENAME?oldReflog():null;
        Path reflogBackup=reflog==null?null:Files.createTempFile(common,"tuink-rename-reflog-",".backup");
        if(reflogBackup!=null)Files.write(reflogBackup,reflog);
        boolean refAttempted=false,reflogPublished=false;
        try(var config=configChange?new Config(change.preview().configVersion()):null) {
            String newRef=(action==DELETE_TAG?"refs/tags/":"refs/heads/")+name;
            if(config!=null) {
                if(action==RENAME)config.edit("--rename-section","branch."+target.name(),"branch."+name);
                else if(action==DELETE_BRANCH)config.edit("--remove-section","branch."+target.name());
                else if(action==CLEAR_UPSTREAM) {config.unset("branch."+target.name()+".remote");config.unset("branch."+target.name()+".merge");}
                else {
                    var up=action==TRACK?target:change.upstream();
                    if(up==null||!up.remote()||!up.location().equals(target.location()))throw GitReadContext.invalid("Select a remote-tracking upstream");
                    read.verifyRef(up.ref(),up.objectId());String[] tracking=tracking(up.ref());
                    String local=action==TRACK?name:target.name();
                    config.edit("--replace-all","branch."+local+".remote",tracking[0]);
                    config.edit("--replace-all","branch."+local+".merge",tracking[1]);
                }
            }
            monitor.phase(RepositoryOperation.Phase.RUNNING);verify();
            var transaction=new StringBuilder("start\n");
            if(action==RENAME||action==DELETE_BRANCH||action==DELETE_TAG) transaction.append("delete ").append(target.ref()).append(' ').append(target.objectId()).append('\n');
            else if(!target.ref().isEmpty())transaction.append("verify ").append(target.ref()).append(' ').append(target.objectId()).append('\n');
            if(action==NEW_BRANCH||action==TRACK||action==RENAME) transaction.append("create ").append(newRef).append(' ').append(target.commitId()).append('\n');
            if(action==UPSTREAM&&change.upstream()!=null&&!change.upstream().ref().equals(target.ref()))
                transaction.append("verify ").append(change.upstream().ref()).append(' ').append(change.upstream().objectId()).append('\n');
            if(!target.head().objectId().isEmpty()&&!target.ref().equals("refs/heads/"+target.head().name()))
                transaction.append("verify HEAD ").append(target.head().objectId()).append('\n');
            transaction.append("prepare\ncommit\n");
            refAttempted=true;
            command(List.of("update-ref","--no-deref","--stdin","-m","TUInk: "+change.label()),transaction.toString().getBytes(StandardCharsets.UTF_8),monitor);
            if(reflog!=null){restoreReflog(newRef,reflog);reflogPublished=true;}
            if(config!=null)config.publish(monitor);
        }catch(IOException|InterruptedException|RuntimeException failed) {
            if(reflogBackup!=null&&refAttempted&&!reflogPublished) {
                if(failed instanceof InterruptedException)Thread.currentThread().interrupt();
                throw new IOException(Objects.toString(failed.getMessage(),"Rename interrupted")+" · original reflog backup: "+reflogBackup,failed);
            }
            throw failed;
        }finally{
            if(reflogBackup!=null&&(!refAttempted||reflogPublished))Files.deleteIfExists(reflogBackup);
        }
        if(change.switchAfter()&&(action==NEW_BRANCH||action==TRACK))switchTo("refs/heads/"+name,target.commitId(),monitor);
        return target.commitId();
    }
    private void requireVersion() throws IOException,InterruptedException {
        var output=read.run(true,"version");
        var version=java.util.regex.Pattern.compile("git version (\\d+)\\.(\\d+).*").matcher(GitReadContext.utf8(output.stdout()).strip());
        if(output.exitCode()!=0||!version.matches()||Integer.parseInt(version.group(1))<2
                ||Integer.parseInt(version.group(1))==2&&Integer.parseInt(version.group(2))<36)
            throw new GitProcess.Failure(RepositoryService.Problem.UNSUPPORTED_GIT,"Local branch/tag actions require Git 2.36 or newer (NUL-safe worktree listing)");
    }
    private byte[] oldReflog() throws IOException {
        Path path=common.resolve("logs").resolve(target.ref());
        return reflogBytes(path);
    }
    private byte[] reflogBytes(Path path) throws IOException {
        try(var input=Files.newInputStream(path,LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes=input.readNBytes(4*1024*1024+1);
            if(bytes.length>4*1024*1024)throw GitReadContext.invalid("Branch reflog exceeds 4 MiB; use external Git to rename it");
            return bytes;
        }catch(NoSuchFileException absent){return null;}
    }
    private void restoreReflog(String newRef,byte[] previous) throws IOException,InterruptedException {
        // Complete this bounded metadata publication even after Stop: the old ref/log were already removed.
        var owner=new GitRefs(process,target,java.time.Duration.ofSeconds(5).toNanos(),()->false);
        try(var held=owner.lease(newRef)) {
            if(!owner.oid(newRef).equals(target.commitId()))throw GitReadContext.changed("Renamed branch moved before reflog publication");
            Path path=common.resolve("logs").resolve(newRef);Files.createDirectories(path.getParent());
            Path lock=path.resolveSibling(path.getFileName()+".lock");boolean acquired=false;
            try(var channel=FileChannel.open(lock,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)) {
                acquired=true;byte[] addition=reflogBytes(path);if(addition==null)addition=new byte[0];
                for(byte[] part:List.of(previous,addition)){var buffer=ByteBuffer.wrap(part);while(buffer.hasRemaining())channel.write(buffer);}
                channel.force(true);channel.close();Files.move(lock,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            }finally{if(acquired)Files.deleteIfExists(lock);}
        }
    }
    private void switchTo(String ref,String expected,RepositoryOperation.Monitor monitor) throws IOException,InterruptedException {
        try(var held=lease(ref)) {
            read.verify(target.head());read.verifyRef(ref,expected);
            String used=occupied(ref);
            if(!used.isEmpty()&&!Path.of(used).equals(root))throw GitReadContext.changed("Branch is checked out in "+GitPath.display(used));
            GitLocalOperation.protectCheckout(read,GitLocalOperation.checkoutPaths(read,target.head().objectId(),expected));
            monitor.phase(RepositoryOperation.Phase.RUNNING);
            // No force, merge, auto-stash, recursive submodule update or implicit remote guessing.
            var paths=GitLocalOperation.checkoutPaths(read,target.head().objectId(),expected);
            var args=List.of("switch","--no-guess","--no-recurse-submodules","--no-overwrite-ignore","--",ref.substring("refs/heads/".length()));
            var output=process.checkout(read,paths,()->{read.verify(target.head());read.verifyRef(ref,expected);GitLocalOperation.protectCheckout(read,paths);},args,new byte[0],deadline,cancelled,monitor);
            if(output.exitCode()!=0)throw GitReadContext.changed("Git refused Switch: "+GitReadContext.utf8(output.stderr()));
        }
    }
    private AutoCloseableLease lease(String ref) throws IOException,InterruptedException {
        if(ref.isEmpty())return new AutoCloseableLease(null,null);
        filesStorage();
        if(read.run(true,"check-ref-format",ref).exitCode()!=0)throw GitReadContext.invalid("Invalid ref");
        Path lock=common.resolve(ref+".lock");Files.createDirectories(lock.getParent());
        try {return new AutoCloseableLease(lock,FileChannel.open(lock,StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS));}
        catch(FileAlreadyExistsException busy){throw GitReadContext.changed("Selected ref is locked by another Git operation");}
    }
    private void filesStorage() throws IOException,InterruptedException {
        var storage=read.run(true,"config","--get","extensions.refStorage");
        if(storage.exitCode()==0&&!GitReadContext.utf8(storage.stdout()).strip().equals("files"))
            throw GitReadContext.invalid("Switch, Rename and tag source leases currently require Git files ref storage");
    }
    private record AutoCloseableLease(Path lock,FileChannel channel) implements AutoCloseable {
        @Override public void close() throws IOException {if(channel!=null)try{channel.close();}finally{Files.deleteIfExists(lock);}}
    }
    private void command(List<String> arguments,byte[] input,RepositoryOperation.Monitor monitor) throws IOException,InterruptedException {
        var args=new ArrayList<String>(List.of("--literal-pathspecs","--no-replace-objects","--git-dir="+admin,"--work-tree="+root));args.addAll(arguments);
        var out=process.write(root,args,input,null,deadline,cancelled,monitor);
        if(out.exitCode()!=0)throw new GitProcess.Failure(RepositoryService.Problem.COMMAND_FAILED,"Git refused: "+GitPath.display(GitReadContext.utf8(out.stderr())).strip());
    }
    String oid(String ref) throws IOException,InterruptedException {
        if(ref.isEmpty())return "";var out=read.run(true,"rev-parse","--verify","--end-of-options",ref);
        return out.exitCode()==0?GitReadContext.utf8(out.stdout()).strip():"";
    }
    String upstream(String ref) throws IOException,InterruptedException {
        if(!ref.startsWith("refs/heads/"))return "";
        return GitReadContext.utf8(read.query(true,"for-each-ref","--format=%(upstream)","--",ref)).strip();
    }
    private String occupied(String ref) throws IOException,InterruptedException {
        if(!ref.startsWith("refs/heads/"))return "";
        String path="";
        for(String item:GitReadContext.utf8(read.query(true,"worktree","list","--porcelain","-z")).split("\0")) {
            if(item.startsWith("worktree "))path=item.substring(9);
            if(item.equals("branch "+ref))return path;
        }
        return "";
    }
    private String[] tracking(String ref) throws IOException,InterruptedException {
        var matches=new ArrayList<String[]>();
        for(String remote:GitReadContext.utf8(read.query(true,"remote")).split("\n")) {
            if(remote.isEmpty())continue;
            var specs=read.run(true,"config","--get-all","remote."+remote+".fetch");
            if(specs.exitCode()!=0)continue;
            for(String spec:GitReadContext.utf8(specs.stdout()).split("\n")) {
                if(spec.startsWith("+"))spec=spec.substring(1);int colon=spec.indexOf(':');if(colon<0)continue;
                String from=spec.substring(0,colon),to=spec.substring(colon+1);int star=to.indexOf('*');
                if(star<0&&to.equals(ref))matches.add(new String[]{remote,from});
                else if(star>=0&&from.indexOf('*')>=0&&ref.startsWith(to.substring(0,star))&&ref.endsWith(to.substring(star+1)))
                    matches.add(new String[]{remote,from.replace("*",ref.substring(star,ref.length()-(to.length()-star-1)))});
            }
        }
        if(matches.size()!=1)throw GitReadContext.invalid("Cannot uniquely map upstream through remote fetch refspecs");
        return matches.get(0);
    }
    private Path configFile() throws IOException {return common.resolve("config").toRealPath();}
    String configVersion() throws IOException {
        try {
            var digest=java.security.MessageDigest.getInstance("SHA-256");Path path=configFile();
            digest.update(path.toString().getBytes(StandardCharsets.UTF_8));digest.update((byte)0);digest.update(configBytes(path));
            return java.util.HexFormat.of().formatHex(digest.digest());
        }
        catch(java.security.NoSuchAlgorithmException e){throw new AssertionError(e);}
    }
    String indexVersion() throws IOException,InterruptedException {
        try {return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(read.query(true,"ls-files","--stage","-z")));}
        catch(java.security.NoSuchAlgorithmException e){throw new AssertionError(e);}
    }
    private static byte[] configBytes(Path file) throws IOException {
        byte[] bytes=GitConfigFile.read(file);
        if(bytes==null)throw GitReadContext.changed("Local config disappeared");
        return bytes;
    }
    private final class Config implements AutoCloseable {
        final GitConfigFile transaction;
        final Path candidate;
        Config(String expected) throws IOException {
            if(!configVersion().equals(expected))throw GitReadContext.changed("Git config changed; reopen action");
            transaction=new GitConfigFile(common.resolve("config"));
            try {
                if(!configVersion().equals(expected))throw GitReadContext.changed("Git config changed while locking; reopen action");
                candidate=transaction.candidate;
            } catch(IOException|RuntimeException|Error failure) {
                try {transaction.close();}catch(IOException secondary){failure.addSuppressed(secondary);}
                throw failure;
            }
        }
        void edit(String... args) throws IOException,InterruptedException {
            var command=new ArrayList<String>(List.of("config","--file",candidate.toString()));command.addAll(List.of(args));
            var out=read.run(true,command.toArray(String[]::new));
            if(out.exitCode()!=0&&!(out.exitCode()==128&&(args[0].equals("--rename-section")||args[0].equals("--remove-section"))))
                throw GitReadContext.invalid("Cannot prepare branch configuration");
        }
        void unset(String key) throws IOException,InterruptedException {
            var out=read.run(true,"config","--file",candidate.toString(),"--unset-all",key);
            if(out.exitCode()!=0&&out.exitCode()!=5)throw GitReadContext.invalid("Cannot clear branch upstream");
        }
        void publish(RepositoryOperation.Monitor monitor) throws IOException,InterruptedException {
            transaction.publish(()->{
                GitWriteCoordinator.check(deadline,cancelled);read.verifyLocation();
                monitor.phase(RepositoryOperation.Phase.PUBLISHING);
            });
        }
        @Override public void close() throws IOException {
            transaction.close();
        }
    }
}
