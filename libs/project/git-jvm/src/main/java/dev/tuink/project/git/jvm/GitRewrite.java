package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryRewrite.*;
import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Reviewed native sequencer operations; no synthetic commits or checkout implementation. */
final class GitRewrite {
    private final GitCliRepositoryService service;
    private final GitProcess process;
    private final long timeout,writeTimeout;
    private final GitMerge merge;
    GitRewrite(GitCliRepositoryService service,GitProcess process,long timeout,long writeTimeout) {
        this.service=service;this.process=process;this.timeout=timeout;this.writeTimeout=writeTimeout;
        merge=new GitMerge(service,process,timeout,writeTimeout);
    }
    private GitReadContext read(RepositorySnapshot.Location location,BooleanSupplier stopped) { return new GitReadContext(process,timeout,location,stopped); }
    private RepositoryMerge.State state(RepositoryBranches.Request context,BooleanSupplier stopped) throws IOException,InterruptedException { return merge.state(context,stopped); }
    private void current(RepositoryMerge.State expected,BooleanSupplier stopped) throws IOException,InterruptedException {
        var actual=state(new RepositoryBranches.Request(expected.snapshot().location(),expected.snapshot().head()),stopped);
        if(!actual.version().equals(expected.version())||!actual.snapshot().entries().equals(expected.snapshot().entries())||actual.snapshot().truncated()!=expected.snapshot().truncated())
            throw GitReadContext.changed("HEAD, operation, index or saved files changed; Review again");
    }
    private String resolve(GitReadContext read,String value) throws IOException,InterruptedException {
        if(value.isBlank()||value.length()>4096||value.startsWith("-")||value.codePoints().anyMatch(Character::isISOControl))throw GitReadContext.invalid("Choose one ref or commit");
        String oid=GitReadContext.utf8(read.query(true,"rev-parse","--verify","--end-of-options",value+"^{commit}")).strip();
        if(!oid.matches("[0-9a-f]{40}|[0-9a-f]{64}"))throw GitReadContext.invalid("Cannot resolve the selected commit");
        return oid;
    }
    private List<Commit> commits(GitReadContext read,List<String> revision,boolean series) throws IOException,InterruptedException {
        var args=new ArrayList<>(List.of("log","-z","--encoding=UTF-8","--format=%H%x00%P%x00%B","--max-count=201"));
        if(series)args.addAll(List.of("--reverse","--topo-order"));else args.add("-1");args.addAll(revision);
        byte[] bytes=read.query(true,args.toArray(String[]::new));var fields=new ArrayList<String>();int start=0;
        for(int end=0;end<bytes.length;end++)if(bytes[end]==0) { fields.add(GitReadContext.utf8(Arrays.copyOfRange(bytes,start,end)));start=end+1; }
        if(start!=bytes.length||fields.size()%3!=0)throw GitReadContext.invalid("Invalid commit series");
        var result=new ArrayList<Commit>();
        for(int i=0;i<fields.size();i+=3) {
            String oid=fields.get(i),parents=fields.get(i+1),message=fields.get(i+2);
            if(!oid.matches("[0-9a-f]{40}|[0-9a-f]{64}")||!parents.isEmpty()&&!parents.matches("[0-9a-f]{40,64}( [0-9a-f]{40,64})*")||message.getBytes(StandardCharsets.UTF_8).length>64*1024)throw GitReadContext.invalid("Commit metadata is unsupported or exceeds 64 KiB");
            result.add(new Commit(oid,parents.isEmpty()?List.of():List.of(parents.split(" ")),message));
        }
        if(result.size()>200)throw GitReadContext.invalid("Replay preview exceeds 200 commits; choose a smaller range");
        return List.copyOf(result);
    }
    Draft draft(Spec spec,BooleanSupplier stopped) throws IOException,InterruptedException {
        var before=state(spec.context(),stopped);if(before.active())throw GitReadContext.invalid("Finish the current Git operation first");
        if(before.snapshot().truncated())throw GitReadContext.invalid("Status is incomplete; increase the entry limit");
        if(before.snapshot().head().objectId().isEmpty())throw GitReadContext.invalid("Create the first commit before replaying history");
        if(before.snapshot().entries().stream().anyMatch(e->!e.untracked()))throw GitReadContext.invalid("Commit or stash saved tracked changes first");
        var read=read(spec.context().location(),stopped);String source="",upstream="",onto="";List<Commit> commits,flattened=List.of();
        if(spec.mode().rebase()) {
            upstream=resolve(read,spec.upstream());onto=spec.onto().isBlank()?upstream:resolve(read,spec.onto());
            var all=commits(read,List.of(upstream+".."+before.snapshot().head().objectId()),true);
            if(spec.mode()==Mode.PRESERVE) {
                if(spec.flatten())throw GitReadContext.invalid("Preserve merges cannot flatten the graph");
                var ids=all.stream().map(Commit::objectId).collect(java.util.stream.Collectors.toSet());
                for(var c:all){if(c.parents().size()>2||c.parents().size()>1&&c.parents().stream().anyMatch(p->!ids.contains(p)))throw GitReadContext.invalid("Preserve mode needs two-parent merges fully inside the reviewed series");for(String parent:c.parents())if(!ids.contains(parent)&&read.run(true,"merge-base","--is-ancestor",parent,upstream).exitCode()!=0)throw GitReadContext.invalid("Rebase cousins separately; this mode preserves branches descending from upstream");}
                commits=all;
            }else {
                flattened=all.stream().filter(c->c.parents().size()>1).toList();
                if(!flattened.isEmpty()&&!spec.flatten())throw GitReadContext.invalid("The series contains merges; explicitly choose Flatten merges or Rebase preserving merges");
                commits=all.stream().filter(c->c.parents().size()<=1).toList();
            }
        } else {
            source=resolve(read,spec.source());commits=commits(read,List.of(source),false);
            if(commits.isEmpty())throw GitReadContext.invalid("Selected commit is unavailable");
        }
        String history=read.historyVersion();current(before,stopped);
        return new Draft(spec,before,source,upstream,onto,commits,flattened,history);
    }
    private void verify(Draft draft,BooleanSupplier stopped) throws IOException,InterruptedException {
        current(draft.before(),stopped);var read=read(draft.spec().context().location(),stopped);var spec=draft.spec();
        if(!draft.historyVersion().equals(read.historyVersion()))throw GitReadContext.changed("History interpretation changed; build a new plan");
        if(spec.mode().rebase()) {
            if(!resolve(read,spec.upstream()).equals(draft.upstreamId())||!resolve(read,spec.onto().isBlank()?spec.upstream():spec.onto()).equals(draft.ontoId()))throw GitReadContext.changed("Upstream or onto moved; build a new plan");
        } else if(!resolve(read,spec.source()).equals(draft.sourceId()))throw GitReadContext.changed("The selected source moved; Review again");
    }
    Plan prepare(Draft draft,List<Step> steps,BooleanSupplier stopped) throws IOException,InterruptedException {
        verify(draft,stopped);String validation=RepositoryRewrite.validate(draft,steps);if(!validation.isEmpty())throw GitReadContext.invalid(validation);GitRewriteSession.messages(steps);
        if(draft.spec().mode()!=Mode.INTERACTIVE&&!steps.equals(draft.steps()))throw GitReadContext.invalid("Only Interactive rebase accepts a changed plan");
        if(!draft.spec().mode().rebase()) {
            int count=draft.commits().get(0).parents().size(),parent=draft.spec().mainline();
            if(count>1&&(parent<1||parent>count))throw GitReadContext.invalid("Choose the merge parent explicitly");
            if(count<=1&&parent!=0)throw GitReadContext.invalid("Mainline is only applicable to a merge commit");
        }
        var read=read(draft.before().snapshot().location(),stopped);var checkout=paths(draft,read,stopped);
        GitLocalOperation.protectCheckout(read,checkout);
        var paths=new LinkedHashSet<>(checkout);
        for(var entry:draft.before().snapshot().entries()) {paths.add(entry.path());if(entry.originalPath()!=null)paths.add(entry.originalPath());}
        if(paths.size()>5000)throw GitReadContext.invalid("Replay affects more than 5000 paths");
        var list=List.copyOf(paths);String work=merge.workingVersion(read,list);
        verify(draft,stopped);return new Plan(draft,steps,list,work,null,"","");
    }
    private List<GitPath> paths(Draft draft,GitReadContext read,BooleanSupplier stopped) throws IOException,InterruptedException {
        var paths=new LinkedHashSet<GitPath>();
        if(draft.spec().mode().rebase()) {
            changes(read,draft.before().snapshot().head().objectId(),draft.ontoId(),paths);
            if(!draft.commits().isEmpty()) {
                String input=String.join("\n",draft.commits().stream().map(Commit::objectId).toList())+"\n";
                var output=process.readInput(read.root(),List.of("diff-tree","--stdin","--root","-r","--no-renames","--name-only","--no-commit-id","-z"),input.getBytes(StandardCharsets.US_ASCII),System.nanoTime()+timeout,stopped);
                if(output.exitCode()!=0)throw GitReadContext.invalid("Cannot inspect replay paths");
                byte[] bytes=output.stdout();int start=0;
                for(int end=0;end<bytes.length;end++)if(bytes[end]==0) { paths.add(new GitPath(Arrays.copyOfRange(bytes,start,end)));start=end+1; }
                if(start!=bytes.length)throw GitReadContext.invalid("Invalid replay paths");
            }
        } else {
            var commit=draft.commits().get(0);int parent=draft.spec().mainline();String base=commit.parents().isEmpty()?"":commit.parents().get(parent==0?0:parent-1);
            changes(read,base,commit.objectId(),paths);
        }
        if(paths.size()>5000)throw GitReadContext.invalid("Replay affects more than 5000 paths");return List.copyOf(paths);
    }
    private void changes(GitReadContext read,String before,String after,Set<GitPath> paths) throws IOException,InterruptedException {
        var result=GitTreeReader.changes(read,before,after,5001);if(result.truncated())throw GitReadContext.invalid("Replay file list is incomplete");
        for(var change:result.changes()) { if(change.beforePath()!=null)paths.add(change.beforePath());if(change.afterPath()!=null)paths.add(change.afterPath()); }
    }
    Continuation continuation(RepositoryMerge.State before,BooleanSupplier stopped) throws IOException,InterruptedException {
        if(!Set.of(RepositoryMerge.Kind.REBASE,RepositoryMerge.Kind.CHERRY_PICK,RepositoryMerge.Kind.REVERT).contains(before.kind()))throw GitReadContext.changed("The native replay has finished or changed; Refresh operation state");
        current(before,stopped);var read=read(before.snapshot().location(),stopped);var session=GitRewriteSession.load(read.gitDirectory());String message=before.message();
        if(message.isBlank()&&!before.incoming().isEmpty()) {var commits=commits(read,List.of(before.incoming().get(0)),false);if(!commits.isEmpty())message=commits.get(0).message();}
        boolean editable=messageEditable(before,read);
        if(session!=null) {session.verify(before);if(editable)message=session.message(GitRewriteSession.key(read.gitDirectory(),before.kind()),message);}
        if(!editable)message=commits(read,List.of(before.snapshot().head().objectId()),false).get(0).message();
        return new Continuation(before,message,session!=null&&session.managed(),session==null?"":session.version(),editable);
    }
    private boolean messageEditable(RepositoryMerge.State before,GitReadContext read) throws IOException,InterruptedException {
        return before.kind()!=RepositoryMerge.Kind.REBASE||Files.isRegularFile(read.gitDirectory().resolve("rebase-merge/amend"),LinkOption.NOFOLLOW_LINKS)||read.run(true,"diff","--cached","--quiet").exitCode()!=0;
    }
    Plan control(RepositoryMerge.State before,RepositoryMerge.Action action,String message,BooleanSupplier stopped) throws IOException,InterruptedException {
        if(!Set.of(RepositoryMerge.Kind.REBASE,RepositoryMerge.Kind.CHERRY_PICK,RepositoryMerge.Kind.REVERT).contains(before.kind()))throw GitReadContext.invalid("This is not a replay operation");
        var nativePlan=merge.control(before,action,stopped);Continuation continuation;
        if(action==RepositoryMerge.Action.CONTINUE){
            if(before.snapshot().entries().stream().anyMatch(e->!e.untracked()&&e.workTree()!=RepositorySnapshot.Change.NONE))throw GitReadContext.invalid("Save and stage the actual Result before Continue");
            GitRewriteSession.key(read(before.snapshot().location(),stopped).gitDirectory(),before.kind());
            continuation=continuation(before,stopped);
        }else{
            var session=GitRewriteSession.load(read(before.snapshot().location(),stopped).gitDirectory());if(session!=null)session.verify(before);
            continuation=new Continuation(before,"",session!=null&&session.managed(),session==null?"":session.version());
        }
        if(message.indexOf('\0')>=0||message.getBytes(StandardCharsets.UTF_8).length>64*1024||action==RepositoryMerge.Action.CONTINUE&&continuation.messageEditable()&&message.isBlank())throw GitReadContext.invalid("Enter a commit message within 64 KiB");
        if(action==RepositoryMerge.Action.CONTINUE&&!continuation.messageEditable()&&!message.stripTrailing().equals(continuation.message().stripTrailing()))throw GitReadContext.invalid("Index is clean; Continue cannot edit a pending message. Inspect HEAD or use Skip explicitly");
        var context=new RepositoryBranches.Request(before.snapshot().location(),before.snapshot().head());
        Mode mode=before.kind()==RepositoryMerge.Kind.REBASE?Mode.REBASE:before.kind()==RepositoryMerge.Kind.REVERT?Mode.REVERT:Mode.CHERRY_PICK;
        var draft=new Draft(new Spec(context,mode,"","","",0,false),before,"","",before.onto(),List.of(),List.of(),read(before.snapshot().location(),stopped).historyVersion());
        var paths=new LinkedHashSet<>(nativePlan.paths());var read=read(before.snapshot().location(),stopped);
        if(!before.originalHead().isEmpty())changes(read,before.snapshot().head().objectId(),before.originalHead(),paths);
        if(!before.onto().isEmpty())changes(read,before.snapshot().head().objectId(),before.onto(),paths);
        if(paths.size()>5000)throw GitReadContext.invalid("Operation affects more than 5000 paths");
        return new Plan(draft,List.of(),List.copyOf(paths),merge.workingVersion(read,List.copyOf(paths)),action,message,continuation.editorVersion());
    }
    private static List<String> options() {
        return List.of("-c","merge.autoStash=false","-c","rebase.autoStash=false","-c","rebase.autoSquash=false","-c","rebase.updateRefs=false",
            "-c","rebase.abbreviateCommands=false","-c","rebase.instructionFormat=%s","-c","core.commentChar=#","-c","commit.cleanup=verbatim","-c","i18n.commitEncoding=UTF-8","-c","submodule.recurse=false");
    }
    RepositoryWrite.Result write(Plan plan,RepositoryOperation.Monitor monitor,BooleanSupplier stopped) {
        monitor.phase(RepositoryOperation.Phase.QUEUED);long deadline=System.nanoTime()+writeTimeout;boolean[] attempted={false};
        try {return GitWriteCoordinator.run(Path.of(URI.create(plan.location().commonDirectory())),deadline,stopped,()-> {
            if(plan.control()==null)verify(plan.draft(),stopped);else current(plan.draft().before(),stopped);
            var read=read(plan.location(),stopped);
            if(!merge.workingVersion(read,plan.paths()).equals(plan.workingVersion()))throw GitReadContext.changed("Saved files changed after Review");
            if(plan.control()==null)GitLocalOperation.protectCheckout(read,paths(plan.draft(),read,stopped));
            else GitLocalOperation.protectCheckout(read,plan.paths().stream().filter(path->plan.draft().before().snapshot().entries().stream()
                .noneMatch(entry->entry.untracked()&&entry.path().equals(path))).toList());
            var session=GitRewriteSession.load(read.gitDirectory());
            if(plan.control()!=null&&!(session==null?"":session.version()).equals(plan.editorVersion()))throw GitReadContext.changed("Pending replay messages changed; Review again");
            var args=new ArrayList<>(options());var spec=plan.draft().spec();
            if(plan.control()==null&&spec.mode().rebase()) {
                session=GitRewriteSession.create(read.gitDirectory(),plan.draft().before(),plan.draft().ontoId(),plan.steps(),true);
                boolean preserve=spec.mode()==Mode.PRESERVE;if(preserve)session.preserveMerges(plan.draft().upstreamId());
                args.addAll(List.of("-c","sequence.editor="+(preserve?"true":session.sequenceEditor()),"-c","core.editor="+session.editor(),"rebase","--interactive","--no-fork-point","--no-autostash","--no-autosquash",preserve?"--rebase-merges=no-rebase-cousins":"--no-rebase-merges","--reapply-cherry-picks","--empty=keep","--onto",plan.draft().ontoId(),plan.draft().upstreamId()));
            } else if(plan.control()==null) {
                args.addAll(List.of("-c","core.editor=true",spec.mode()==Mode.CHERRY_PICK?"cherry-pick":"revert","--no-edit"));
                if(spec.mode()==Mode.CHERRY_PICK)args.add("--allow-empty");
                if(spec.mainline()>0)args.addAll(List.of("--mainline",Integer.toString(spec.mainline())));
                args.add(plan.draft().sourceId());
            } else {
                if(plan.control()==RepositoryMerge.Action.CONTINUE) {
                    if(session==null)session=GitRewriteSession.create(read.gitDirectory(),plan.draft().before(),plan.draft().before().onto(),List.of(),false);
                    session.verify(plan.draft().before());
                    if(messageEditable(plan.draft().before(),read)) {
                    session.override(GitRewriteSession.key(read.gitDirectory(),plan.draft().before().kind()),plan.message());
                    // Continue may commit with -F/--no-edit and never invoke core.editor.
                    // Supply only the current native step's prepared message, under its lease.
                    Path pending=read.gitDirectory().resolve(plan.draft().before().kind()==RepositoryMerge.Kind.REBASE?"rebase-merge/message":"MERGE_MSG");
                    if(Files.isSymbolicLink(pending)||Files.exists(pending,LinkOption.NOFOLLOW_LINKS)&&!Files.isRegularFile(pending,LinkOption.NOFOLLOW_LINKS))throw GitReadContext.invalid("Pending commit message must be an ordinary file");
                    attempted[0]=true;Files.writeString(pending,plan.message(),StandardCharsets.UTF_8);
                    Path amend=read.gitDirectory().resolve("rebase-merge/amend");
                    if(plan.draft().before().kind()==RepositoryMerge.Kind.REBASE&&Files.isRegularFile(amend,LinkOption.NOFOLLOW_LINKS)&&read.run(true,"diff","--cached","--quiet").exitCode()==0) {
                        var head=commits(read,List.of(plan.head().objectId()),false).get(0);
                        if(!head.message().stripTrailing().equals(plan.message().stripTrailing())) {
                            if(!Files.readString(amend,StandardCharsets.US_ASCII).strip().equals(plan.head().objectId()))throw GitReadContext.changed("The pending amend was changed externally; inspect HEAD before Continue");
                            var amendArgs=new ArrayList<>(options());amendArgs.addAll(List.of("commit","--amend","--only","--file="+pending));
                            monitor.phase(RepositoryOperation.Phase.RUNNING);
                            var amended=process.write(read.root(),amendArgs,new byte[0],null,deadline,stopped,monitor);
                            if(amended.exitCode()!=0)return reconcile(plan,false,GitNetworkSecrets.display(GitReadContext.utf8(amended.stderr())),stopped.getAsBoolean());
                        }
                    }
                    }
                    args.addAll(List.of("-c","core.editor="+session.editor(),"-c","sequence.editor=true"));
                } else args.addAll(List.of("-c","core.editor=true","-c","sequence.editor=true"));
                args.add(plan.draft().before().kind()==RepositoryMerge.Kind.REBASE?"rebase":plan.draft().before().kind()==RepositoryMerge.Kind.REVERT?"revert":"cherry-pick");
                args.add("--"+plan.control().name().toLowerCase(Locale.ROOT));
            }
            var nativeHead=GitChangeState.Refs.capture(read).head();
            var nativeBefore=state(new RepositoryBranches.Request(plan.location(),nativeHead),stopped);
            String nativeWorking=merge.workingVersion(read,plan.paths());
            attempted[0]=true;monitor.phase(RepositoryOperation.Phase.RUNNING);
            var output=process.checkout(read,plan.paths(),()->{current(nativeBefore,stopped);if(!merge.workingVersion(read,plan.paths()).equals(nativeWorking))throw GitReadContext.changed("Saved files changed before native checkout");},args,new byte[0],deadline,stopped,monitor);monitor.phase(RepositoryOperation.Phase.RECONCILING);
            return reconcile(plan,output.exitCode()==0,GitNetworkSecrets.display(GitReadContext.utf8(output.stderr())),stopped.getAsBoolean());
        });} catch(IOException|InterruptedException|RuntimeException failure) {
            boolean interrupted=Thread.interrupted();try {
                String message=GitNetworkSecrets.display(failure.getMessage()==null?"Replay failed":failure.getMessage());
                if(!attempted[0])return new RepositoryWrite.Result(RepositoryStage.Outcome.UNCHANGED,null,"",message,"",stopped.getAsBoolean()||interrupted,false,List.of());
                return reconcile(plan,false,message,stopped.getAsBoolean()||interrupted);
            } finally {if(interrupted)Thread.currentThread().interrupt();}
        } finally {monitor.phase(RepositoryOperation.Phase.FINISHED);}
    }
    private record Observed(RepositoryMerge.State state,String working,String editor,String digest) {}
    private Observed observe(Plan plan) throws IOException,InterruptedException {
        var result=service.status(plan.location().workTree(),()->false);if(!(result instanceof RepositoryService.Ready ready))throw GitReadContext.changed("Cannot read actual repository state");
        var state=state(new RepositoryBranches.Request(plan.location(),ready.snapshot().head()),()->false);var read=read(plan.location(),()->false);String working=merge.workingVersion(read,plan.paths());
        var session=GitRewriteSession.load(read.gitDirectory());String editor=session==null?"":session.version();
        return new Observed(state,working,editor,hash(state.version()+"\0"+state.snapshot().entries()+"\0"+working+"\0"+editor));
    }
    private boolean unchanged(Plan plan,Observed now) {return now.state().version().equals(plan.draft().before().version())&&now.state().snapshot().entries().equals(plan.draft().before().snapshot().entries())&&now.working().equals(plan.workingVersion());}
    private boolean achieved(Plan plan,Observed now) throws IOException,InterruptedException {
        var before=plan.draft().before();var head=now.state().snapshot().head();
        if(plan.control()==RepositoryMerge.Action.ABORT)return now.state().kind()==RepositoryMerge.Kind.NONE&&head.objectId().equals(before.originalHead())&&(before.originalRef().isEmpty()?head.kind()==RepositorySnapshot.HeadKind.DETACHED:head.kind()==RepositorySnapshot.HeadKind.BRANCH&&before.originalRef().equals("refs/heads/"+head.name()));
        if(plan.control()!=null)return !now.state().version().equals(before.version())&&(now.state().kind()==RepositoryMerge.Kind.NONE||now.state().kind()==before.kind());
        if(now.state().kind()!=RepositoryMerge.Kind.NONE||head.kind()!=plan.head().kind()||!head.name().equals(plan.head().name()))return false;
        if(plan.draft().spec().mode().rebase())return read(plan.location(),()->false).run(true,"merge-base","--is-ancestor",plan.draft().ontoId(),head.objectId()).exitCode()==0;
        return !head.objectId().equals(plan.head().objectId());
    }
    private RepositoryWrite.Result reconcile(Plan plan,boolean exited,String diagnostic,boolean stopped) {
        try {
            var now=observe(plan);
            boolean graph=true;
            if(now.state().kind()==RepositoryMerge.Kind.NONE) {var session=GitRewriteSession.load(read(plan.location(),()->false).gitDirectory());if(session!=null) {if(exited&&plan.control()!=RepositoryMerge.Action.ABORT&&!session.preserveUpstream().isBlank())graph=preservedGraph(read(plan.location(),()->false),session.originalHead(),session.preserveUpstream(),session.onto(),now.state().snapshot().head().objectId());session.cleanup();now=observe(plan);} }
            boolean success=exited&&graph&&achieved(plan,now);var outcome=success?RepositoryStage.Outcome.APPLIED:unchanged(plan,now)?RepositoryStage.Outcome.UNCHANGED:RepositoryStage.Outcome.CHANGED;
            String description=success?plan.label()+" completed":now.state().active()?"Paused · "+now.state().label()+" · "+now.state().conflicts().size()+" unresolved path(s); inspect Conflicts / Continue / Skip / Abort":outcome==RepositoryStage.Outcome.UNCHANGED?"No replay changes applied":"Git changed; inspect the actual history before retrying";
            String token=outcome.name()+"|"+now.digest();
            return new RepositoryWrite.Result(outcome,now.state().snapshot(),token,(diagnostic.isBlank()?"":diagnostic.strip()+" · ")+description,now.state().snapshot().head().objectId(),stopped,success,List.of(new RepositoryWrite.Item(plan.target(),outcome,description)));
        } catch(IOException|InterruptedException|RuntimeException failure) {return RepositoryWrite.Result.unknown("Replay result cannot be verified; Check result before retrying");}
    }
    /** Compare ordered parent links, rather than counting merge commits or trusting exit 0. */
    private boolean preservedGraph(GitReadContext read,String original,String upstream,String onto,String head)throws IOException,InterruptedException {
        var old=commits(read,List.of(upstream+".."+original),true);var actual=commits(read,List.of(onto+".."+head),true);
        if(old.size()!=actual.size())return false;var before=new HashMap<String,Commit>();var after=new HashMap<String,Commit>();for(var c:old)before.put(c.objectId(),c);for(var c:actual)after.put(c.objectId(),c);
        var mapping=new HashMap<String,String>();var used=new HashSet<String>();var pending=new ArrayDeque<String[]>();pending.add(new String[]{original,head});
        while(!pending.isEmpty()){var pair=pending.removeFirst();var a=before.get(pair[0]);if(a==null){if(!pair[1].equals(onto))return false;continue;}String prior=mapping.putIfAbsent(pair[0],pair[1]);if(prior!=null){if(!prior.equals(pair[1]))return false;continue;}var b=after.get(pair[1]);if(b==null||!used.add(pair[1])||a.parents().size()!=b.parents().size())return false;for(int i=0;i<a.parents().size();i++)pending.add(new String[]{a.parents().get(i),b.parents().get(i)});}
        return mapping.size()==before.size();
    }
    RepositoryWrite.Result check(Plan plan,String token) {
        boolean interrupted=Thread.interrupted();try {
            var now=observe(plan);String[] proof=token.split("\\|",-1);var outcome=proof.length==2&&proof[1].equals(now.digest())?RepositoryStage.Outcome.valueOf(proof[0]):unchanged(plan,now)?RepositoryStage.Outcome.UNCHANGED:RepositoryStage.Outcome.CHANGED;
            return new RepositoryWrite.Result(outcome,now.state().snapshot(),token,"Actual replay state: "+now.state().label()+" · HEAD @"+now.state().snapshot().head().objectId(),now.state().snapshot().head().objectId(),false,outcome==RepositoryStage.Outcome.APPLIED,List.of());
        } catch(IOException|InterruptedException|RuntimeException failure) {return RepositoryWrite.Result.unknown("Cannot read replay result; refresh the repository");}
        finally {if(interrupted)Thread.currentThread().interrupt();}
    }
    private static String hash(String value) {try {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}catch(NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}}
}
