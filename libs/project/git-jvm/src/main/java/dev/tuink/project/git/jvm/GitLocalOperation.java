package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Local tools share native write ownership, saved-state leases and observed-result receipts. */
abstract class GitLocalOperation<P extends RepositoryLocal.Request> {
    final GitCliRepositoryService service;final GitProcess process;final long timeout,writeTimeout;
    GitLocalOperation(GitCliRepositoryService service,GitProcess process,long timeout,long writeTimeout){this.service=service;this.process=process;this.timeout=timeout;this.writeTimeout=writeTimeout;}
    GitReadContext read(RepositorySnapshot.Location location,BooleanSupplier stop){return new GitReadContext(process,timeout,location,stop);}
    /** Publication callbacks remain valid after a long native transfer, within the original write deadline. */
    GitReadContext read(RepositorySnapshot.Location location,long deadline,BooleanSupplier stop){return new GitReadContext(process,deadline-System.nanoTime(),location,stop);}
    GitMerge merge(){return new GitMerge(service,process,timeout,writeTimeout);}
    RepositorySnapshot snapshot(RepositorySnapshot.Location location,BooleanSupplier stop)throws IOException {
        var result=service.status(location.workTree(),stop);
        if(result instanceof RepositoryService.Ready ready&&ready.snapshot().location().equals(location))return ready.snapshot();
        throw GitReadContext.changed("Repository context changed; Refresh");
    }
    RepositoryBranches.Request context(RepositorySnapshot.Location location,BooleanSupplier stop)throws IOException {var s=snapshot(location,stop);return new RepositoryBranches.Request(location,s.head());}
    RepositoryMerge.State state(RepositoryBranches.Request context,BooleanSupplier stop)throws IOException,InterruptedException {return merge().state(context,stop);}
    RepositoryLocal.Lease lease(RepositoryMerge.State state,List<GitPath> paths,BooleanSupplier stop)throws IOException,InterruptedException {
        if(state.snapshot().truncated()||paths.size()>5000)throw GitReadContext.invalid("Local tool needs complete status and at most 5000 affected paths");
        var read=read(state.snapshot().location(),stop);var lease=new RepositoryLocal.Lease(state,paths,workingVersion(read,paths),refs(read),config(read));current(lease,stop);return lease;
    }
    void current(RepositoryLocal.Lease lease,BooleanSupplier stop)throws IOException,InterruptedException {
        var before=lease.before();var now=state(new RepositoryBranches.Request(before.snapshot().location(),before.snapshot().head()),stop);var read=read(before.snapshot().location(),stop);
        if(!now.version().equals(before.version())||!now.snapshot().entries().equals(before.snapshot().entries())||!refs(read).equals(lease.refs())||!config(read).equals(lease.configVersion())||!workingVersion(read,lease.paths()).equals(lease.workingVersion()))
            throw GitReadContext.changed("HEAD, refs, index, operation or saved files changed; Review again");
    }
    static String hash(byte[] bytes){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}catch(NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}}
    static String hash(String value){return hash(value.getBytes(StandardCharsets.UTF_8));}
    static String config(GitReadContext read)throws IOException,InterruptedException{return hash(read.query(true,"config","--null","--list","--show-origin","--show-scope"));}
    static List<String> zeros(byte[] raw)throws IOException {var out=new ArrayList<String>();int at=0;for(int i=0;i<raw.length;i++)if(raw[i]==0){out.add(GitReadContext.utf8(Arrays.copyOfRange(raw,at,i)));at=i+1;}if(at!=raw.length)throw GitReadContext.invalid("Invalid native path list");return out;}
    static Map<String,String> refs(GitReadContext read)throws IOException,InterruptedException {
        var refs=new TreeMap<String,String>();for(String line:GitReadContext.utf8(read.query(true,"for-each-ref","--format=%(refname)%09%(objectname)")).lines().toList()) {int at=line.indexOf('\t');if(at<0)throw GitReadContext.invalid("Invalid ref list");refs.put(line.substring(0,at),line.substring(at+1));}
        if(refs.size()>5000)throw GitReadContext.invalid("Local tool ref verification exceeds 5000 refs");return refs;
    }
    String resolve(GitReadContext read,String value)throws IOException,InterruptedException {
        if(value.isBlank()||value.startsWith("-")||value.length()>4096||value.chars().anyMatch(c->c<32||c==127))throw GitReadContext.invalid("Choose an existing commit or reference");
        return GitReadContext.utf8(read.query(true,"rev-parse","--verify","--end-of-options",value+"^{commit}")).strip();
    }
    static Path path(GitReadContext read,GitPath path)throws IOException {
        return GitWorkingFiles.path(read,path);
    }
    static Path external(String uri)throws IOException {
        try {Path p=Path.of(URI.create(uri)).toAbsolutePath().normalize();if(!p.isAbsolute()||p.getParent()==null)throw new IllegalArgumentException();return p;}
        catch(IllegalArgumentException bad){throw GitReadContext.invalid("Choose an absolute local file or folder");}
    }
    static String fileVersion(Path file,int maximum)throws IOException {
        if(!Files.exists(file,LinkOption.NOFOLLOW_LINKS))return "absent";
        return hash(fileBytes(file,maximum));
    }
    static byte[] fileBytes(Path file,int maximum)throws IOException {
        if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS)||Files.size(file)>maximum)throw GitReadContext.invalid("Choose a regular file within the transfer size limit");
        try(var input=Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS)){byte[] bytes=input.readNBytes(maximum+1);if(bytes.length>maximum)throw GitReadContext.invalid("File exceeds the transfer size limit");return bytes;}
    }
    static List<GitPath> checkoutPaths(GitReadContext read,String before,String after)throws IOException,InterruptedException {
        var changes=GitTreeReader.changes(read,before,after,5001);
        if(changes.truncated())throw GitReadContext.invalid("Checkout preview exceeds 5000 paths");
        var paths=new LinkedHashSet<GitPath>();
        for(var change:changes.changes()) {
            if(change.beforePath()!=null)paths.add(change.beforePath());
            if(change.afterPath()!=null)paths.add(change.afterPath());
        }
        if(paths.size()>5000)throw GitReadContext.invalid("Checkout preview exceeds 5000 paths");
        return List.copyOf(paths);
    }
    static void protectCheckout(GitReadContext read,List<GitPath> paths)throws IOException,InterruptedException {
        var indexed=GitWorkingFiles.entries(read.query(true,"ls-files","--stage","-z"),false);
        var tracked=new HashSet<GitPath>();var directories=new HashSet<GitPath>();
        byte[] names=read.query(true,"ls-files","-z");int start=0;
        for(int end=0;end<names.length;end++)if(names[end]==0) {
            byte[] name=Arrays.copyOfRange(names,start,end);tracked.add(new GitPath(name));
            for(int at=0;at<name.length;at++)if(name[at]=='/')directories.add(new GitPath(Arrays.copyOf(name,at)));
            start=end+1;
        }
        if(start!=names.length)throw GitReadContext.invalid("Invalid native path list");
        for(var name:paths){read.check();Path file=path(read,name);
            for(Path parent=file.getParent();parent!=null&&!parent.equals(read.root());parent=parent.getParent())
                if(Files.exists(parent,LinkOption.NOFOLLOW_LINKS)&&!Files.isDirectory(parent,LinkOption.NOFOLLOW_LINKS)&&!tracked.contains(relativePath(read,parent)))throw GitReadContext.invalid("Untracked path obstructs checkout: "+name.label());
            if(!Files.exists(file,LinkOption.NOFOLLOW_LINKS))continue;
            // Non-recursive native checkout updates gitlink pointers without owning child files.
            if(indexed.containsKey(name)&&indexed.get(name).mode().equals("160000")) {
                if(!Files.isDirectory(file,LinkOption.NOFOLLOW_LINKS))throw GitReadContext.invalid("Untracked path obstructs a nested repository checkout: "+name.label());
                continue;
            }
            // An index entry proves ownership of a file, never of a replacement directory's contents.
            if(Files.isDirectory(file,LinkOption.NOFOLLOW_LINKS)&&(directories.contains(name)||tracked.contains(name))) {
                try(var walk=Files.walk(file)){var it=walk.iterator();int count=0;while(it.hasNext()){read.check();Path child=it.next();if(++count>5000)throw GitReadContext.invalid("Directory verification exceeds 5000 entries");if(!Files.isDirectory(child,LinkOption.NOFOLLOW_LINKS)&&!tracked.contains(relativePath(read,child)))throw GitReadContext.invalid("Untracked or ignored data obstructs checkout: "+name.label());}}
            }else if(!tracked.contains(name))throw GitReadContext.invalid("Untracked or ignored data obstructs checkout: "+name.label());
        }
    }
    /** URI escapes preserve native filename bytes that Path.toString() may replace. */
    private static GitPath relativePath(GitReadContext read,Path file) {
        String encoded=read.root().toUri().relativize(file.toUri()).toASCIIString();
        var bytes=new ByteArrayOutputStream();
        for(int at=0;at<encoded.length();at++) {
            char c=encoded.charAt(at);
            if(c=='%'){bytes.write(Integer.parseInt(encoded.substring(at+1,at+3),16));at+=2;}
            else bytes.write(c);
        }
        return new GitPath(bytes.toByteArray());
    }
    record Observed(RepositoryMerge.State state,String working,Map<String,String> refs,String config,String domain,String digest) {}
    Observed observe(P plan)throws IOException,InterruptedException {
        if(plan.preparation()!=null){var admission=read(plan.location(),()->false);GitChangeSandbox.attributes(admission,GitChangeState.Index.capture(admission).paths());}
        var ctx=context(plan.location(),()->false);var state=state(ctx,()->false);var read=read(plan.location(),()->false);String working=workingVersion(read,plan.lease().paths()),domain=domain(plan,read);var refs=refs(read);
        String config=config(read);return new Observed(state,working,refs,config,domain,hash(state.version()+state.snapshot().entries()+working+refs+config+domain));
    }
    abstract void validate(P plan,GitReadContext read,BooleanSupplier stop)throws IOException,InterruptedException;
    abstract GitProcess.Output execute(P plan,GitReadContext read,long deadline,BooleanSupplier stop,RepositoryOperation.Monitor monitor)throws IOException,InterruptedException;
    abstract String domain(P plan,GitReadContext read)throws IOException,InterruptedException;
    abstract boolean expected(P plan,Observed after)throws IOException,InterruptedException;
    String workingVersion(GitReadContext read,List<GitPath> paths)throws IOException,InterruptedException{return merge().workingVersion(read,paths);}
    boolean configurationExpected(P plan,Observed after)throws IOException,InterruptedException {return after.config().equals(plan.lease().configVersion());}
    String description(P plan,Observed after){return plan.label()+" · "+after.state().label()+" · HEAD @"+after.state().snapshot().head().objectId();}
    private boolean unchanged(P plan,Observed now)throws IOException,InterruptedException {
        if(plan.preparation() instanceof GitPreparedChange prepared)return prepared.originalResult(read(plan.location(),()->false))&&now.domain().equals(plan.beforeDomain());
        return now.state().version().equals(plan.lease().before().version())&&now.working().equals(plan.lease().workingVersion())&&now.refs().equals(plan.lease().refs())&&now.config().equals(plan.lease().configVersion())&&now.domain().equals(plan.beforeDomain());
    }
    RepositoryWrite.Result write(P plan,RepositoryOperation.Monitor monitor,BooleanSupplier stop) {
        monitor.phase(RepositoryOperation.Phase.QUEUED);boolean[] attempted={false};long deadline=System.nanoTime()+writeTimeout;
        try{return GitWriteCoordinator.run(Path.of(URI.create(plan.location().commonDirectory())),deadline,stop,()->{
            if(plan.preparation() instanceof GitPreparedChange prepared)prepared.validate(read(plan.location(),stop));
            current(plan.lease(),stop);var read=read(plan.location(),deadline,stop);validate(plan,read,stop);attempted[0]=true;monitor.phase(RepositoryOperation.Phase.RUNNING);
            var output=execute(plan,read,deadline,stop,monitor);monitor.phase(RepositoryOperation.Phase.RECONCILING);return result(plan,output.exitCode()==0,stop.getAsBoolean(),GitNetworkSecrets.display(GitReadContext.utf8(output.stderr())));
        });}catch(IOException|InterruptedException|RuntimeException failure){boolean interrupted=Thread.interrupted();try {
            if(!attempted[0])return new RepositoryWrite.Result(RepositoryStage.Outcome.UNCHANGED,null,"",GitNetworkSecrets.display(Objects.toString(failure.getMessage(),"Local operation refused")),"",stop.getAsBoolean()||interrupted,false,List.of());
            return result(plan,false,stop.getAsBoolean()||interrupted,Objects.toString(failure.getMessage(),"Local operation interrupted"));
        }finally{if(interrupted)Thread.currentThread().interrupt();}}finally{plan.close();monitor.phase(RepositoryOperation.Phase.FINISHED);}
    }
    private RepositoryWrite.Result result(P plan,boolean exited,boolean stopped,String diagnostic) {
        try {var now=observe(plan);boolean applied=exited&&configurationExpected(plan,now)&&expected(plan,now);var outcome=applied?RepositoryStage.Outcome.APPLIED:unchanged(plan,now)?RepositoryStage.Outcome.UNCHANGED:RepositoryStage.Outcome.CHANGED;
            String text=(diagnostic.isBlank()?exited&&!applied?"Result differs from the reviewed operation; inspect actual changes · ":"":diagnostic.strip()+" · ")+description(plan,now);
            if(plan.preparation() instanceof GitPreparedChange prepared&&!prepared.recovery.isEmpty())text+=" · Recovery: "+prepared.recovery;
            return new RepositoryWrite.Result(outcome,now.state().snapshot(),outcome.name()+"|"+now.digest(),text,now.state().snapshot().head().objectId(),stopped,applied&&!stopped,List.of(new RepositoryWrite.Item(plan.target(),outcome,text)));
        }catch(IOException|InterruptedException|RuntimeException failure){return RepositoryWrite.Result.unknown("Cannot establish local operation result; Check result before retrying"+(plan.preparation() instanceof GitPreparedChange prepared&&!prepared.recovery.isEmpty()?" · Recovery: "+prepared.recovery:""));}
    }
    RepositoryWrite.Result check(P plan,String token) {
        boolean interrupted=Thread.interrupted();try {var now=observe(plan);String[] proof=token.split("\\|",-1);boolean preparedResult=!(plan.preparation() instanceof GitPreparedChange prepared)||prepared.currentResult(read(plan.location(),()->false));var outcome=proof.length==2&&proof[1].equals(now.digest())&&preparedResult?RepositoryStage.Outcome.valueOf(proof[0]):unchanged(plan,now)?RepositoryStage.Outcome.UNCHANGED:RepositoryStage.Outcome.CHANGED;String text=description(plan,now);
            return new RepositoryWrite.Result(outcome,now.state().snapshot(),outcome.name()+"|"+now.digest(),text,now.state().snapshot().head().objectId(),false,outcome==RepositoryStage.Outcome.APPLIED,List.of());
        }catch(IOException|InterruptedException|RuntimeException failure){return RepositoryWrite.Result.unknown("Local operation result is unknown; Check result before retrying");}finally{if(interrupted)Thread.currentThread().interrupt();}
    }
}
