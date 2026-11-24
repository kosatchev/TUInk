package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryRecovery.*;
import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/** Reset is a native operation with the same leases, write gate and receipts as Merge. */
final class GitRecovery {
    private final GitCliRepositoryService service;
    private final GitProcess process;
    private final long timeout,writeTimeout;
    GitRecovery(GitCliRepositoryService service,GitProcess process,long timeout,long writeTimeout) { this.service=service;this.process=process;this.timeout=timeout;this.writeTimeout=writeTimeout; }
    private GitMerge merge() { return new GitMerge(service,process,timeout,writeTimeout); }
    private GitReadContext read(RepositorySnapshot.Location location,BooleanSupplier stop) { return new GitReadContext(process,timeout,location,stop); }
    private RepositorySnapshot snapshot(RepositorySnapshot.Location location,BooleanSupplier stop)throws IOException {
        var result=service.status(location.workTree(),stop);
        if(result instanceof RepositoryService.Ready ready&&ready.snapshot().location().equals(location))return ready.snapshot();
        throw GitReadContext.changed("Repository context changed; Refresh");
    }
    private String resolve(GitReadContext read,String source)throws IOException,InterruptedException {
        if(source.isBlank()||source.length()>4096||source.startsWith("-")||source.chars().anyMatch(c->c<32||c==127))throw GitReadContext.invalid("Choose an existing commit or ref");
        return GitReadContext.utf8(read.query(true,"rev-parse","--verify","--end-of-options",source+"^{commit}")).strip();
    }
    Catalog reflog(RepositoryBranches.Request context,String ref,int limit,BooleanSupplier stop)throws IOException,InterruptedException {
        if(limit<1||limit>5000)throw GitReadContext.invalid("Reflog view supports up to 5000 entries");
        var read=read(context.location(),stop);read.verify(context.head());
        if(ref.isBlank()||ref.startsWith("-")||ref.length()>1024||read.run(true,"check-ref-format","--allow-onelevel",ref).exitCode()!=0)throw GitReadContext.invalid("Choose HEAD or a reference name");
        String logRef=ref;
        if(!ref.equals("HEAD")) {var canonical=read.run(true,"rev-parse","--symbolic-full-name","--verify","--end-of-options",ref);if(canonical.exitCode()==0)logRef=GitReadContext.utf8(canonical.stdout()).strip();}
        byte[] raw;
        if(read.run(true,"reflog","exists",logRef).exitCode()!=0)raw=new byte[0];
        else raw=read.query(true,"reflog","show","-z","--date=raw","--format=%H%x00%gD%x00%gs%x00%gn%x00%ge","--max-count="+(limit+1),logRef,"--");
        var fields=new ArrayList<String>();int start=0;
        for(int end=0;end<raw.length;end++)if(raw[end]==0) { fields.add(GitReadContext.utf8(Arrays.copyOfRange(raw,start,end)));start=end+1; }
        if(start!=raw.length||fields.size()%5!=0)throw GitReadContext.invalid("Invalid native reflog data");
        var entries=new ArrayList<Entry>();var pattern=Pattern.compile("^.+@\\{([0-9]+) [+-][0-9]{4}\\}$");
        for(int at=0;at<fields.size();at+=5) {
            String oid=fields.get(at),selector=fields.get(at+1);var timestamp=pattern.matcher(selector);
            if(!oid.matches("[0-9a-f]{40}|[0-9a-f]{64}")||!timestamp.matches())throw GitReadContext.invalid("Unsupported reflog identity");
            entries.add(new Entry(oid,selector,Long.parseLong(timestamp.group(1)),fields.get(at+2),fields.get(at+3),fields.get(at+4)));
        }
        boolean truncated=entries.size()>limit;if(truncated)entries.remove(entries.size()-1);
        read.verify(context.head());return new Catalog(snapshot(context.location(),stop),ref,entries,hash(raw),truncated,limit);
    }
    Plan prepare(Spec spec,BooleanSupplier stop)throws IOException,InterruptedException {
        var before=merge().state(spec.context(),stop);
        if(before.active()||before.snapshot().truncated())throw GitReadContext.invalid("Finish the current operation and load complete status before Reset");
        if(spec.context().head().objectId().isEmpty())throw GitReadContext.invalid("Create the first commit before Reset");
        var read=read(spec.context().location(),stop);String oid=resolve(read,spec.source());
        String tree=GitReadContext.utf8(read.query(true,"rev-parse","--verify",oid+"^{tree}")).strip();
        var changes=GitTreeReader.changes(read,spec.context().head().objectId(),oid,5001);
        if(changes.truncated())throw GitReadContext.invalid("Reset affects more than 5000 paths");
        var paths=new LinkedHashSet<GitPath>();
        for(var change:changes.changes()) {
            if(change.beforePath()!=null)paths.add(change.beforePath());if(change.afterPath()!=null)paths.add(change.afterPath());
            if(spec.mode()==Mode.HARD&&(change.beforeMode().equals("160000")||change.afterMode().equals("160000")))throw GitReadContext.invalid("Reset of submodules needs external Git; nested repositories are kept");
        }
        for(var entry:before.snapshot().entries())if(!entry.untracked()) {paths.add(entry.path());if(entry.originalPath()!=null)paths.add(entry.originalPath());}
        if(spec.mode()==Mode.HARD) {
            // Status omits these entries even though a hard reset can replace their saved bytes.
            GitWorkingFiles.flags(GitWorkingFiles.flagsManifest(read)).forEach((path,flag)->{if(flag!='H')paths.add(path);});
        }
        if(paths.size()>5000)throw GitReadContext.invalid("Reset affects more than 5000 paths");
        var list=List.copyOf(paths);if(spec.mode()==Mode.HARD)blockers(read,oid,list);
        String working=merge().workingVersion(read,list);current(before,stop);
        if(!resolve(read,spec.source()).equals(oid))throw GitReadContext.changed("Reset target moved; Review again");
        return new Plan(spec,before,oid,tree,list,working);
    }
    private void current(RepositoryMerge.State before,BooleanSupplier stop)throws IOException,InterruptedException {
        var now=merge().state(new RepositoryBranches.Request(before.snapshot().location(),before.snapshot().head()),stop);
        if(!now.version().equals(before.version())||!now.snapshot().entries().equals(before.snapshot().entries()))throw GitReadContext.changed("HEAD, index or working status changed; Review Reset again");
    }
    /** Native hard reset deletes untracked obstructions; refuse them before dispatch. */
    private void blockers(GitReadContext read,String target,List<GitPath> paths)throws IOException,InterruptedException {
        var indexed=GitWorkingFiles.entries(read.query(true,"ls-files","--stage","-z"),true);
        var destination=GitWorkingFiles.treeEntries(read,target);
        for(var path:paths)if(destination.containsKey(path)&&destination.get(path).mode().equals("160000")
            || indexed.containsKey(path)&&indexed.get(path).mode().equals("160000"))
            throw GitReadContext.invalid("Use external Git for a nested repository Reset");
        // Reset visits the entire index/tree, including clean and status-hidden entries. Inspect
        // their physical shape as well as the reviewed changes, without inflating the write scope.
        var checked=new LinkedHashSet<GitPath>();
        indexed.forEach((path,entry)->{if(!entry.mode().equals("160000"))checked.add(path);});
        destination.forEach((path,entry)->{if(!entry.mode().equals("160000"))checked.add(path);});
        GitLocalOperation.protectCheckout(read,List.copyOf(checked));
    }
    private record Observed(RepositoryMerge.State state,String working,String tree,String digest) {}
    private Observed observe(Plan plan)throws IOException,InterruptedException {
        var snapshot=snapshot(plan.location(),()->false);var after=merge().state(new RepositoryBranches.Request(snapshot.location(),snapshot.head()),()->false);var read=read(plan.location(),()->false);
        String working=merge().workingVersion(read,plan.paths());var treeOutput=read.run(true,"diff-index","--cached","--quiet",plan.targetId(),"--");String tree=treeOutput.exitCode()==0?plan.targetTree():"";
        return new Observed(after,working,tree,hash((after.version()+working+tree+after.snapshot().entries()).getBytes(StandardCharsets.UTF_8)));
    }
    RepositoryWrite.Result write(Plan plan,RepositoryOperation.Monitor monitor,BooleanSupplier stop) {
        monitor.phase(RepositoryOperation.Phase.QUEUED);boolean[] attempted={false};long deadline=System.nanoTime()+writeTimeout;
        try {return GitWriteCoordinator.run(Path.of(URI.create(plan.location().commonDirectory())),deadline,stop,()->{
            current(plan.before(),stop);var read=read(plan.location(),stop);
            if(!resolve(read,plan.spec().source()).equals(plan.targetId()))throw GitReadContext.changed("Reset target moved; Review again");
            if(!merge().workingVersion(read,plan.paths()).equals(plan.workingVersion()))throw GitReadContext.changed("Working files changed after Reset Review");
            if(plan.changesFiles())blockers(read,plan.targetId(),plan.paths());
            attempted[0]=true;monitor.phase(RepositoryOperation.Phase.RUNNING);
            var output=process.checkout(read,plan.paths(),()->{current(plan.before(),stop);if(!merge().workingVersion(read,plan.paths()).equals(plan.workingVersion()))throw GitReadContext.changed("Working files changed after Reset Review");if(plan.changesFiles())blockers(read,plan.targetId(),plan.paths());},List.of("-c","submodule.recurse=false","reset","--"+plan.spec().mode().name().toLowerCase(Locale.ROOT),"--no-recurse-submodules",plan.targetId(),"--"),new byte[0],deadline,stop,monitor);
            monitor.phase(RepositoryOperation.Phase.RECONCILING);return result(plan,output.exitCode()==0,stop.getAsBoolean(),GitNetworkSecrets.display(GitReadContext.utf8(output.stderr())));
        });}catch(IOException|InterruptedException|RuntimeException failure) {
            boolean interrupted=Thread.interrupted();try {
                if(!attempted[0])return new RepositoryWrite.Result(RepositoryStage.Outcome.UNCHANGED,null,"",GitNetworkSecrets.display(Objects.toString(failure.getMessage(),"Reset refused")),"",stop.getAsBoolean()||interrupted,false,List.of());
                return result(plan,false,stop.getAsBoolean()||interrupted,Objects.toString(failure.getMessage(),"Reset interrupted"));
            }finally {if(interrupted)Thread.currentThread().interrupt();}
        }finally {monitor.phase(RepositoryOperation.Phase.FINISHED);}
    }
    private RepositoryWrite.Result result(Plan plan,boolean exited,boolean stopped,String diagnostic) {
        try {
            var now=observe(plan);boolean expected=now.state().snapshot().head().objectId().equals(plan.targetId())&&!now.state().active();
            expected&=now.state().snapshot().head().kind()==plan.head().kind()&&(plan.head().kind()!=RepositorySnapshot.HeadKind.BRANCH||now.state().snapshot().head().name().equals(plan.head().name()));
            if(plan.spec().mode()==Mode.SOFT)expected&=now.state().indexManifest().equals(plan.before().indexManifest())&&now.working().equals(plan.workingVersion());
            else {expected&=now.tree().equals(plan.targetTree());if(plan.changesFiles())expected&=now.state().snapshot().entries().stream().allMatch(RepositorySnapshot.Entry::untracked);else expected&=now.working().equals(plan.workingVersion());}
            boolean unchanged=now.state().version().equals(plan.before().version())&&now.working().equals(plan.workingVersion());
            var outcome=exited&&expected?RepositoryStage.Outcome.APPLIED:unchanged?RepositoryStage.Outcome.UNCHANGED:RepositoryStage.Outcome.CHANGED;
            String message=(diagnostic.isBlank()?"":diagnostic.strip()+" · ")+plan.label()+" · HEAD @"+now.state().snapshot().head().objectId();
            return new RepositoryWrite.Result(outcome,now.state().snapshot(),outcome.name()+"|"+now.digest(),message,now.state().snapshot().head().objectId(),stopped,outcome==RepositoryStage.Outcome.APPLIED,List.of(new RepositoryWrite.Item(plan.target(),outcome,message)));
        }catch(IOException|InterruptedException|RuntimeException failure) {return RepositoryWrite.Result.unknown("Cannot establish Reset result; Check result before retrying");}
    }
    RepositoryWrite.Result check(Plan plan,String token) {
        boolean interrupted=Thread.interrupted();try {
            var now=observe(plan);String[] proof=token.split("\\|",-1);var outcome=proof.length==2&&proof[1].equals(now.digest())?RepositoryStage.Outcome.valueOf(proof[0]):now.state().version().equals(plan.before().version())&&now.working().equals(plan.workingVersion())?RepositoryStage.Outcome.UNCHANGED:RepositoryStage.Outcome.CHANGED;
            return new RepositoryWrite.Result(outcome,now.state().snapshot(),token,"Actual Reset state · HEAD @"+now.state().snapshot().head().objectId(),now.state().snapshot().head().objectId(),false,outcome==RepositoryStage.Outcome.APPLIED,List.of());
        }catch(IOException|InterruptedException|RuntimeException failure) {return RepositoryWrite.Result.unknown("Reset result is unavailable; Refresh");}finally {if(interrupted)Thread.currentThread().interrupt();}
    }
    private static String hash(byte[] value) {try {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));}catch(NoSuchAlgorithmException failure) {throw new AssertionError(failure);}}
}
