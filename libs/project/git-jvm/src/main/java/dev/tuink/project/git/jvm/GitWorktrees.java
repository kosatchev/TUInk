package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryWorktrees.*;
import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Native Git discovers registrations; removal retires complete stores without recursive cleanup. */
final class GitWorktrees extends GitLocalOperation<Plan> {
    GitWorktrees(GitCliRepositoryService service,GitProcess process,long timeout,long writeTimeout){super(service,process,timeout,writeTimeout);}
    private static String directoryUri(Path path){String uri=path.toUri().toString();return uri.endsWith("/")?uri:uri+"/";}
    Catalog catalog(RepositoryBranches.Request context,BooleanSupplier stop)throws IOException,InterruptedException {
        var snapshot=snapshot(context.location(),stop);var read=read(context.location(),stop);read.verify(context.head());
        var version=java.util.regex.Pattern.compile("git version (\\d+)\\.(\\d+).*").matcher(GitReadContext.utf8(read.query(true,"version")).strip());
        if(!version.matches()||Integer.parseInt(version.group(1))<2||Integer.parseInt(version.group(1))==2&&Integer.parseInt(version.group(2))<36)throw GitReadContext.invalid("Worktree tools require Git 2.36 or newer");
        byte[] raw=read.query(true,"worktree","list","--porcelain","-z");var entries=new ArrayList<Entry>();var fields=new HashMap<String,String>();boolean first=true;
        for(String row:zeros(raw)) {
            if(row.isEmpty()) {
                if(!fields.containsKey("worktree"))continue;Path path=Path.of(fields.get("worktree")).toAbsolutePath().normalize();
                entries.add(new Entry(directoryUri(path),fields.getOrDefault("HEAD",""),fields.getOrDefault("branch",""),fields.containsKey("bare"),first,fields.containsKey("locked"),fields.getOrDefault("locked",""),fields.getOrDefault("prunable",""),!Files.isDirectory(path)));first=false;fields.clear();
                if(entries.size()>5000)throw GitReadContext.invalid("Worktree list exceeds 5000 entries");
            }else {int at=row.indexOf(' ');fields.put(at<0?row:row.substring(0,at),at<0?"":row.substring(at+1));}
        }
        if(!fields.isEmpty())throw GitReadContext.invalid("Incomplete worktree record");
        read.verify(context.head());return new Catalog(snapshot,entries,hash(hash(raw)+entries));
    }
    private Catalog catalog(RepositorySnapshot.Location location,BooleanSupplier stop)throws IOException,InterruptedException {return catalog(context(location,stop),stop);}
    private Entry selected(Spec spec,Catalog now)throws IOException {
        if(spec.entry()==null)throw GitReadContext.invalid("Select a worktree");
        return now.entries().stream().filter(e->e.directory().equals(spec.entry().directory())).findFirst().orElseThrow(()->GitReadContext.changed("Selected worktree disappeared; Refresh"));
    }
    private void unusedDestination(Spec spec,Catalog catalog)throws IOException {
        Path dest=external(spec.path());if(Files.exists(dest,LinkOption.NOFOLLOW_LINKS))throw GitReadContext.invalid("Destination must not exist; choose a new worktree folder");
        Path parent=dest.getParent();if(!Files.isDirectory(parent,LinkOption.NOFOLLOW_LINKS)||!parent.toRealPath().equals(parent))throw GitReadContext.invalid("Choose an existing physical parent folder");
        Path common=Path.of(URI.create(catalog.snapshot().location().commonDirectory()));
        if(dest.startsWith(common))throw GitReadContext.invalid("Worktree destination is inside repository metadata");
        for(var entry:catalog.entries())if(!entry.bare()&&dest.startsWith(Path.of(URI.create(entry.directory()))))throw GitReadContext.invalid("Choose a destination outside existing worktrees");
    }
    private String targetVersion(GitReadContext owner,Entry entry,BooleanSupplier stop,boolean requireClean)throws IOException,InterruptedException {
        Path dir=Path.of(URI.create(entry.directory()));if(!Files.exists(dir,LinkOption.NOFOLLOW_LINKS))return "absent";
        var snapshot=snapshotForEntry(entry,stop);var read=read(snapshot.location(),stop);var state=state(new RepositoryBranches.Request(snapshot.location(),snapshot.head()),stop);
        GitNativeCheckout.requireSettled(read.gitDirectory());
        GitWorktreeRetirement.linked(owner,read);
        if(!snapshot.location().commonDirectory().equals(currentCommon))throw GitReadContext.invalid("Selected folder belongs to a different repository");
        var locks=new ArrayList<String>();for(Path lock:List.of(read.gitDirectory().resolve("index.lock"),read.gitDirectory().resolve("HEAD.lock"),Path.of(URI.create(currentCommon)).resolve("packed-refs.lock")))if(Files.exists(lock,LinkOption.NOFOLLOW_LINKS))locks.add(lock.toString());
        if(!entry.branch().isBlank()){Path lock=Path.of(URI.create(currentCommon)).resolve(entry.branch()+".lock");if(Files.exists(lock,LinkOption.NOFOLLOW_LINKS))locks.add(lock.toString());}
        if(requireClean&&!locks.isEmpty())throw GitReadContext.changed("Selected worktree has an active Git lock; wait for that operation: "+locks.getFirst());
        String changes=GitReadContext.utf8(read.query(true,"status","--porcelain=v1","-z","--untracked-files=all","--ignored"));
        if(requireClean&&(state.active()||!changes.isEmpty()))throw GitReadContext.invalid("Move/Remove requires a clean worktree, including untracked and ignored files; save or relocate them first");
        var paths=new ArrayList<GitPath>();for(String name:zeros(read.query(true,"ls-files","-z")))paths.add(new GitPath(name.getBytes(StandardCharsets.UTF_8)));
        if(paths.size()>5000)throw GitReadContext.invalid("Worktree verification exceeds 5000 paths");
        return hash(state.version()+merge().workingVersion(read,paths)+changes+locks+GitOwnedDirectory.accessFingerprint(dir));
    }
    private String currentCommon;
    private RepositorySnapshot snapshotForEntry(Entry entry,BooleanSupplier stop)throws IOException {
        var result=service.status(entry.directory(),stop);if(result instanceof RepositoryService.Ready ready)return ready.snapshot();throw GitReadContext.changed("Worktree is unavailable or its Git link changed");
    }
    private void ownedRepair(Spec spec,Catalog catalog)throws IOException {
        Path dir=external(spec.path()),file=dir.resolve(".git");if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)||Files.size(file)>65536)throw GitReadContext.invalid("Choose the relocated linked worktree folder");
        String text=Files.readString(file,StandardCharsets.UTF_8).strip();if(!text.startsWith("gitdir: "))throw GitReadContext.invalid("Worktree Git link is invalid");
        Path admin=Path.of(text.substring(8));if(!admin.isAbsolute())admin=dir.resolve(admin);admin=admin.normalize();
        Path common=Path.of(URI.create(catalog.snapshot().location().commonDirectory()));
        if(!admin.getParent().equals(common.resolve("worktrees"))||!Files.isDirectory(admin,LinkOption.NOFOLLOW_LINKS))throw GitReadContext.invalid("Repair target is not a linked worktree of this repository");
        Path pointer=admin.resolve("gitdir");if(!Files.isRegularFile(pointer,LinkOption.NOFOLLOW_LINKS)||Files.size(pointer)>65536)throw GitReadContext.invalid("Worktree administration link is unavailable");
        Path recorded=Path.of(Files.readString(pointer,StandardCharsets.UTF_8).strip()).toAbsolutePath().normalize();
        if(spec.entry()!=null&&!recorded.equals(Path.of(URI.create(spec.entry().directory())).resolve(".git")))throw GitReadContext.changed("Repair target no longer matches the selected record");
    }
    private String prune(GitReadContext read)throws IOException,InterruptedException {var output=read.run(true,"worktree","prune","--dry-run","--verbose","--expire=now");if(output.exitCode()!=0)throw GitReadContext.invalid("Cannot preview worktree pruning");return GitReadContext.utf8(output.stdout())+GitReadContext.utf8(output.stderr());}
    Plan prepare(Spec spec,BooleanSupplier stop)throws IOException,InterruptedException {
        var before=state(new RepositoryBranches.Request(spec.catalog().snapshot().location(),spec.catalog().snapshot().head()),stop);if(before.active())throw GitReadContext.invalid("Finish the active Git operation before changing worktrees");
        currentCommon=before.snapshot().location().commonDirectory();var catalog=catalog(new RepositoryBranches.Request(before.snapshot().location(),before.snapshot().head()),stop);
        if(!catalog.version().equals(spec.catalog().version()))throw GitReadContext.changed("Worktrees changed; Refresh and Review again");var read=read(before.snapshot().location(),stop);var details=new ArrayList<String>();String target="",version="";
        if(spec.action()==Action.CREATE) {
            unusedDestination(spec,catalog);target=resolve(read,spec.source());
            if(!spec.newBranch().isBlank()) {
                if(!RepositoryRefs.validName(spec.newBranch())||read.run(true,"check-ref-format","--branch",spec.newBranch()).exitCode()!=0)throw GitReadContext.invalid("Choose a valid new local branch name");
                String ref="refs/heads/"+spec.newBranch();if(refs(read).containsKey(ref)||catalog.entries().stream().anyMatch(e->e.branch().equals(ref)))throw GitReadContext.invalid("New branch already exists or is checked out");
            }else {
                String ref=spec.source().startsWith("refs/heads/")?spec.source():"refs/heads/"+spec.source();
                if(!Objects.equals(refs(read).get(ref),target))throw GitReadContext.invalid("Choose an existing local branch, or enter a New branch name");
                if(catalog.entries().stream().anyMatch(e->e.branch().equals(ref)))throw GitReadContext.invalid("Branch is already checked out in another worktree");
            }
            details.add("Create: "+external(spec.path()));details.add("Source @"+target);details.add("Branch: "+(spec.newBranch().isBlank()?spec.source():spec.newBranch()));
        }else if(spec.action()==Action.PRUNE){details.add("Preserve and unregister missing unlocked administration records · expire=now");String preview=prune(read);GitWorktreeRetirement.pruning(read,preview);details.addAll(preview.isBlank()?List.of("Nothing to prune"):preview.lines().toList());}
        else {
            Entry entry=selected(spec,catalog);if(entry.main()||entry.bare())throw GitReadContext.invalid("This action requires a linked worktree");
            if((spec.action()==Action.MOVE||spec.action()==Action.REMOVE)&&entry.directory().equals(before.snapshot().location().workTree()))throw GitReadContext.invalid("Open another worktree before Move/Remove");
            if((spec.action()==Action.MOVE||spec.action()==Action.REMOVE)&&entry.locked())throw GitReadContext.invalid("Unlock this worktree before Move/Remove");
            if(spec.action()==Action.MOVE||spec.action()==Action.REMOVE){if(entry.missing())throw GitReadContext.invalid("Missing worktree: use Repair or Prune preview");version=targetVersion(read,entry,stop,true);}
            if(spec.action()==Action.MOVE)unusedDestination(spec,catalog);
            if(spec.action()==Action.REPAIR)ownedRepair(spec,catalog);
            if(spec.action()==Action.LOCK&&entry.locked()||spec.action()==Action.UNLOCK&&!entry.locked())throw GitReadContext.changed("Worktree lock state changed; Refresh");
            if(spec.reason().indexOf('\0')>=0||spec.reason().length()>4096)throw GitReadContext.invalid("Lock reason exceeds the supported length");
            details.add("Selected: "+Path.of(URI.create(entry.directory())));details.add("Branch: "+entry.branch()+" @"+entry.objectId());
            if(spec.action()==Action.MOVE||spec.action()==Action.REPAIR)details.add("Destination: "+external(spec.path()));
            if(spec.action()==Action.REMOVE)details.add("Unregister this clean linked folder; keep its branch, shared objects and complete worktree/child administration in recovery.");
        }
        var lease=lease(before,List.of(),stop);var preliminary=new Plan(spec,lease,target,version,"",details);return new Plan(spec,lease,target,version,domain(preliminary,read),details);
    }
    @Override void validate(Plan plan,GitReadContext read,BooleanSupplier stop)throws IOException,InterruptedException {
        currentCommon=plan.location().commonDirectory();var now=catalog(plan.location(),stop);if(!now.version().equals(plan.spec().catalog().version())||!domain(plan,read).equals(plan.beforeDomain()))throw GitReadContext.changed("Worktree, lock, folder or preview changed; Review again");
        if(plan.spec().action()==Action.CREATE){unusedDestination(plan.spec(),now);if(!resolve(read,plan.spec().source()).equals(plan.targetId()))throw GitReadContext.changed("Worktree source moved; Review again");}
        if(plan.spec().action()==Action.MOVE)unusedDestination(plan.spec(),now);
        if(plan.spec().action()==Action.REPAIR)ownedRepair(plan.spec(),now);
        if(plan.spec().action()==Action.REMOVE||plan.spec().action()==Action.MOVE)targetVersion(read,selected(plan.spec(),now),stop,true);
        if(plan.spec().action()==Action.PRUNE)GitWorktreeRetirement.pruning(read,prune(read));
    }
    @Override GitProcess.Output execute(Plan plan,GitReadContext read,long deadline,BooleanSupplier stop,RepositoryOperation.Monitor monitor)throws IOException,InterruptedException {
        var spec=plan.spec();var args=new ArrayList<String>(List.of("worktree"));String path=spec.entry()==null?"":Path.of(URI.create(spec.entry().directory())).toString();
        if(spec.action()==Action.PRUNE) {
            var records=GitWorktreeRetirement.pruning(read,prune(read));
            if(records.isEmpty())return new GitProcess.Output(0,new byte[0],new byte[0]);
            var journal=GitChangeJournal.nativeCheckout(read,"Worktree prune");GitNativeCheckout.recovery(journal.directory);
            GitWorktreeRetirement.prune(read,records,journal,()->validate(plan,read,stop),monitor);
            return new GitProcess.Output(0,new byte[0],new byte[0]);
        }
        switch(spec.action()) {
            case CREATE->{args.add("add");if(!spec.newBranch().isBlank())args.addAll(List.of("-b",spec.newBranch()));String source=spec.newBranch().isBlank()?spec.source().replaceFirst("^refs/heads/",""):plan.targetId();args.addAll(List.of("--",external(spec.path()).toString(),source));}
            case MOVE->args.addAll(List.of("move","--",path,external(spec.path()).toString()));
            case REMOVE->{ /* The registration and working directory are retired below. */ }
            case LOCK->{args.addAll(List.of("lock","--reason",spec.reason(),"--",path));}
            case UNLOCK->args.addAll(List.of("unlock","--",path));
            case REPAIR->args.addAll(List.of("repair","--",external(spec.path()).toString()));
            case PRUNE->throw new IllegalStateException("Prune must retire its reviewed records");
        }
        if(spec.action()==Action.CREATE||spec.action()==Action.MOVE||spec.action()==Action.REMOVE) {
            var journal=GitChangeJournal.nativeCheckout(read,"Worktree "+spec.action());GitNativeCheckout.recovery(journal.directory);
            Path owned=journal.directory.resolve("owned-worktree");
            validate(plan,read,stop);journal.state("PREPARED");
            GitProcess.Output output;
            if(spec.action()==Action.REMOVE) {
                var selected=snapshotForEntry(spec.entry(),stop);
                GitWorktreeRetirement.remove(read,read(selected.location(),stop),journal,()->validate(plan,read,stop),monitor);
                output=new GitProcess.Output(0,new byte[0],new byte[0]);
            } else {
                Path destination=external(spec.path());var reserved=GitOwnedDirectory.reserve(destination,false);
                if(spec.action()==Action.CREATE) {
                    var create=new ArrayList<String>(List.of("worktree","add"));if(!spec.newBranch().isBlank())create.addAll(List.of("-b",spec.newBranch()));
                    create.addAll(List.of("--",owned.toString(),spec.newBranch().isBlank()?spec.source().replaceFirst("^refs/heads/",""):plan.targetId()));
                    output=process.ownedWrite(read.root(),create,new byte[0],null,deadline,stop,monitor);
                } else output=process.ownedWrite(read.root(),List.of("worktree","move","--",path,owned.toString()),new byte[0],null,deadline,stop,monitor);
                if(Files.isDirectory(owned)) {
                    monitor.phase(RepositoryOperation.Phase.PUBLISHING);GitOwnedDirectory.publish(owned,reserved,read);
                    var repaired=process.ownedWrite(read.root(),List.of("worktree","repair","--",destination.toString()),new byte[0],null,deadline,stop,monitor);
                    GitChangeSandbox.require(repaired,"Cannot bind the published worktree");GitOwnedDirectory.refreshIndex(process,destination,deadline,stop);
                }
            }
            journal.state(output.exitCode()==0?"COMPLETED":"NATIVE_FAILED");return output;
        }
        return process.ownedWrite(read.root(),args,new byte[0],null,deadline,stop,monitor);
    }
    @Override String domain(Plan plan,GitReadContext read)throws IOException,InterruptedException {
        currentCommon=plan.location().commonDirectory();var catalog=catalog(plan.location(),read.cancelled);String extra="";var spec=plan.spec();
        if(spec.entry()!=null&&(spec.action()==Action.MOVE||spec.action()==Action.REMOVE))extra=targetVersion(read,spec.entry(),read.cancelled,false);
        if(!spec.path().isBlank()) {Path p=external(spec.path());extra+="|"+Files.exists(p,LinkOption.NOFOLLOW_LINKS);if(spec.action()==Action.REPAIR)extra+="|"+fileVersion(p.resolve(".git"),65536);}
        if(spec.action()==Action.PRUNE)extra+="|"+prune(read);return hash(catalog.version()+extra);
    }
    @Override boolean expected(Plan plan,Observed now)throws IOException,InterruptedException {
        if(!now.state().version().equals(plan.lease().before().version())||!now.state().snapshot().entries().equals(plan.lease().before().snapshot().entries()))return false;
        var catalog=catalog(plan.location(),()->false);var spec=plan.spec();var expectedRefs=new TreeMap<>(plan.lease().refs());
        if(spec.action()==Action.CREATE&&!spec.newBranch().isBlank())expectedRefs.put("refs/heads/"+spec.newBranch(),plan.targetId());if(!expectedRefs.equals(now.refs()))return false;
        String uri=spec.path().isBlank()?"":directoryUri(external(spec.path()));var target=catalog.entries().stream().filter(e->e.directory().equals(uri)).findFirst().orElse(null);
        return switch(spec.action()) {
            case CREATE->target!=null&&target.objectId().equals(plan.targetId())&&target.branch().equals("refs/heads/"+(spec.newBranch().isBlank()?spec.source().replaceFirst("^refs/heads/",""):spec.newBranch()));
            case MOVE->target!=null&&target.objectId().equals(spec.entry().objectId())&&target.branch().equals(spec.entry().branch())&&catalog.entries().stream().noneMatch(e->e.directory().equals(spec.entry().directory()))&&targetVersion(read(plan.location(),()->false),target,()->false,true).equals(plan.targetVersion());
            case REMOVE->catalog.entries().stream().noneMatch(e->e.directory().equals(spec.entry().directory()))&&!Files.exists(Path.of(URI.create(spec.entry().directory())),LinkOption.NOFOLLOW_LINKS);
            case LOCK->catalog.entries().stream().anyMatch(e->e.directory().equals(spec.entry().directory())&&e.locked()&&e.lockReason().equals(spec.reason()));
            case UNLOCK->catalog.entries().stream().anyMatch(e->e.directory().equals(spec.entry().directory())&&!e.locked());
            case REPAIR->target!=null&&!target.missing()&&snapshotForEntry(target,()->false).location().commonDirectory().equals(plan.location().commonDirectory());
            case PRUNE->prune(read(plan.location(),()->false)).isBlank();
        };
    }
}
