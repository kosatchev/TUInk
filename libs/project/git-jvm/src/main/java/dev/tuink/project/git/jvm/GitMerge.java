package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryMerge.*;
import java.io.*;
import java.net.URI;
import java.nio.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.security.*;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Native Git owns operation metadata, conflict stages, checkout filters and index publication. */
final class GitMerge {
    private final GitCliRepositoryService service;
    private final GitProcess process;
    private final long timeout,writeTimeout;
    GitMerge(GitCliRepositoryService service,GitProcess process,long timeout,long writeTimeout){this.service=service;this.process=process;this.timeout=timeout;this.writeTimeout=writeTimeout;}
    private GitReadContext reader(RepositorySnapshot.Location location,BooleanSupplier stopped){return new GitReadContext(process,timeout,location,stopped);}
    static final List<String> METADATA=List.of("MERGE_HEAD","MERGE_MSG","MERGE_MODE","MERGE_AUTOSTASH","CHERRY_PICK_HEAD","REVERT_HEAD","REBASE_HEAD","ORIG_HEAD",
        "rebase-merge/head-name","rebase-merge/onto","rebase-merge/orig-head","rebase-merge/msgnum","rebase-merge/end","rebase-merge/stopped-sha","rebase-merge/git-rebase-todo","rebase-merge/done","rebase-merge/message","rebase-merge/amend",
        "rebase-apply/rebasing","rebase-apply/applying","rebase-apply/head-name","rebase-apply/onto","rebase-apply/orig-head","rebase-apply/next","rebase-apply/last","rebase-apply/final-commit","rebase-apply/author-script","sequencer/todo","sequencer/head",
        "BISECT_START","BISECT_LOG","BISECT_TERMS","BISECT_EXPECTED_REV","BISECT_NAMES","BISECT_ANCESTORS_OK","BISECT_RUN");
    static Map<String,String> metadata(GitReadContext read)throws IOException,InterruptedException{
        var result=new LinkedHashMap<String,String>();
        for(String key:METADATA){read.check();Path file=read.gitDirectory().resolve(key);if(Files.isRegularFile(file)){if(Files.size(file)>128*1024)throw GitReadContext.invalid("Operation metadata exceeds 128 KiB: "+key);result.put(key,Files.readString(file,StandardCharsets.UTF_8));}}
        for(String key:List.of("rebase-merge","rebase-apply","sequencer"))if(Files.isDirectory(read.gitDirectory().resolve(key)))result.put(key,"directory");
        return result;
    }
    static String metadataVersion(GitReadContext read)throws IOException,InterruptedException{return hash(metadata(read).toString().getBytes(StandardCharsets.UTF_8));}
    private static String hash(byte[] bytes){try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}catch(NoSuchAlgorithmException impossible){throw new AssertionError(impossible);}}
    private RepositorySnapshot snapshot(RepositorySnapshot.Location location,BooleanSupplier stopped)throws IOException {
        var result=service.status(location.workTree(),stopped);if(result instanceof RepositoryService.Ready ready&&ready.snapshot().location().equals(location))return ready.snapshot();
        throw GitReadContext.changed(result instanceof RepositoryService.Failure failed?failed.message():"Repository context is unavailable");
    }
    State state(RepositoryBranches.Request context,BooleanSupplier stopped)throws IOException,InterruptedException{
        var snapshot=snapshot(context.location(),stopped);var read=reader(context.location(),stopped);read.verify(context.head());
        var meta=metadata(read);String manifest=GitCommit.manifest(read),flags=GitWorkingFiles.flagsManifest(read);var paths=new LinkedHashSet<GitPath>();for(var stage:stages(read))paths.add(stage.path);
        Kind kind=meta.containsKey("rebase-merge")||meta.containsKey("rebase-apply/rebasing")?Kind.REBASE:meta.containsKey("rebase-apply/applying")?Kind.AM:meta.containsKey("rebase-apply")?Kind.UNKNOWN:
            meta.containsKey("MERGE_HEAD")?Kind.MERGE:meta.containsKey("REVERT_HEAD")?Kind.REVERT:meta.containsKey("CHERRY_PICK_HEAD")?Kind.CHERRY_PICK:
            meta.containsKey("sequencer")?meta.getOrDefault("sequencer/todo","").stripLeading().startsWith("revert ")?Kind.REVERT:meta.getOrDefault("sequencer/todo","").stripLeading().startsWith("pick ")?Kind.CHERRY_PICK:Kind.UNKNOWN:meta.containsKey("BISECT_START")?Kind.BISECT:paths.isEmpty()?Kind.NONE:Kind.UNMERGED;
        var incoming=new ArrayList<String>();String incomingText=kind==Kind.MERGE?meta.getOrDefault("MERGE_HEAD",""):kind==Kind.REBASE?meta.getOrDefault("REBASE_HEAD",meta.getOrDefault("rebase-merge/stopped-sha","")):kind==Kind.REVERT?meta.getOrDefault("REVERT_HEAD",""):meta.getOrDefault("CHERRY_PICK_HEAD","");
        for(String oid:incomingText.lines().toList())if(oid.matches("[0-9a-f]{40}|[0-9a-f]{64}"))incoming.add(oid);
        String mv=hash(meta.toString().getBytes(StandardCharsets.UTF_8));String version=hash((snapshot.head().kind()+"\0"+snapshot.head().name()+"\0"+snapshot.head().objectId()+"\0"+manifest+"\0"+flags+"\0"+mv).getBytes(StandardCharsets.UTF_8));
        var details=new ArrayList<String>();details.add("HEAD: "+snapshot.head().label()+" @"+snapshot.head().objectId());details.add("Unmerged paths: "+paths.size());
        for(var entry:meta.entrySet())if(!entry.getKey().equals("MERGE_MSG"))details.add(entry.getKey()+": "+GitPath.display(entry.getValue().strip()));
        if(kind==Kind.UNMERGED)details.add("Git did not record an operation owner. Resolve/stage files; no Continue, Skip or Abort is invented (including Stash conflicts).");
        if(kind==Kind.REBASE)details.add("Stage 2: rebased HEAD/onto tree; stage 3: replayed commit. These are not the original branch's ours/theirs roles.");
        read.verify(snapshot.head());if(!manifest.equals(GitCommit.manifest(read))||!flags.equals(GitWorkingFiles.flagsManifest(read))||!mv.equals(metadataVersion(read)))throw GitReadContext.changed("Operation changed while reading; Refresh");
        String original=kind==Kind.REBASE?meta.getOrDefault("rebase-merge/orig-head",meta.getOrDefault("rebase-apply/orig-head",meta.getOrDefault("ORIG_HEAD",snapshot.head().objectId()))):kind==Kind.AM?meta.getOrDefault("rebase-apply/orig-head",meta.getOrDefault("ORIG_HEAD",snapshot.head().objectId())):meta.getOrDefault("sequencer/head",snapshot.head().objectId());
        String originalRef=kind==Kind.REBASE?meta.getOrDefault("rebase-merge/head-name",meta.getOrDefault("rebase-apply/head-name","")):snapshot.head().kind()==RepositorySnapshot.HeadKind.BRANCH?"refs/heads/"+snapshot.head().name():"";originalRef=originalRef.strip();if(!originalRef.startsWith("refs/heads/"))originalRef="";
        return new State(snapshot,kind,version,mv,manifest,incoming,meta.getOrDefault("rebase-merge/onto",meta.getOrDefault("rebase-apply/onto","")).strip(),original.strip(),originalRef,meta.getOrDefault("MERGE_MSG",meta.getOrDefault("rebase-merge/message",meta.getOrDefault("rebase-apply/final-commit",""))),List.copyOf(paths),details);
    }
    private State current(State expected,BooleanSupplier stopped)throws IOException,InterruptedException{
        var actual=state(new RepositoryBranches.Request(expected.snapshot().location(),expected.snapshot().head()),stopped);
        if(!actual.version().equals(expected.version()))throw GitReadContext.changed("Operation or conflict stages changed; Refresh and review again");return actual;
    }
    private record Stage(GitPath path,String mode,String oid,int number){}
    private List<Stage> stages(GitReadContext read)throws IOException,InterruptedException{
        byte[] bytes=read.query(true,"ls-files","--unmerged","-z");var result=new ArrayList<Stage>();int at=0;
        for(int end=0;end<bytes.length;end++)if(bytes[end]==0){int tab=at;while(tab<end&&bytes[tab]!='\t')tab++;if(tab==end)throw GitReadContext.invalid("Malformed conflict stage");String[] fields=new String(bytes,at,tab-at,StandardCharsets.US_ASCII).split(" ");if(fields.length!=3)throw GitReadContext.invalid("Malformed conflict stage");int number=Integer.parseInt(fields[2]);if(number<1||number>3)throw GitReadContext.invalid("Invalid conflict stage");result.add(new Stage(new GitPath(Arrays.copyOfRange(bytes,tab+1,end)),fields[0],fields[1],number));at=end+1;}
        if(result.size()>15000)throw GitReadContext.invalid("Conflict list exceeds 5000 paths");return result;
    }
    Conflict conflict(State expected,GitPath path,BooleanSupplier stopped)throws IOException,InterruptedException{
        var state=current(expected,stopped);if(!state.conflicts().contains(path))throw GitReadContext.changed("Selected path is no longer unmerged");var read=reader(state.snapshot().location(),stopped);var entries=stages(read);var sides=new ArrayList<Side>();
        for(int number=1;number<=3;number++){
            final int selected=number;var entry=entries.stream().filter(s->s.path.equals(path)&&s.number==selected).findFirst().orElse(null);
            String role=number==1?"Base · index stage 1":number==2?state.kind()==Kind.REBASE?"Current · rebased HEAD/onto · stage 2":"Current · HEAD · stage 2":state.kind()==Kind.REBASE?"Incoming · replayed REBASE_HEAD · stage 3":"Incoming · "+(state.kind()==Kind.MERGE?"MERGE_HEAD":"operation input")+" · stage 3";
            if(entry==null){sides.add(new Side(number,path,"","",role,List.of(),"Absent side"));continue;}
            String problem="",text="";List<String> lines=List.of();
            if(!Set.of("100644","100755").contains(entry.mode))problem="File mode "+entry.mode+" · use a file decision";
            else try{byte[] blob=read.blob(entry.oid);for(byte value:blob)if(value==0)throw new CharacterCodingException();text=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(blob)).toString();lines=Arrays.asList(text.split("\\r\\n|\\n|\\r",-1));}
            catch(CharacterCodingException binary){problem="Binary or non-UTF-8 content · use a file decision";}
            catch(IOException limited){problem=limited.getMessage();}
            sides.add(new Side(number,path,entry.mode,entry.oid,role,lines,text,problem));
        }
        if(path.utf8().isEmpty()){current(state,stopped);return new Conflict(state,path,sides.get(0),sides.get(1),sides.get(2),"unavailable","Raw byte path · versions are read only; use external Git for a file decision",false);}
        String disk=diskVersion(read,path);Path working=workingPath(read,path);String fileState=Files.isSymbolicLink(working)?"Symbolic link":Files.isRegularFile(working)?"Saved working file":Files.exists(working)?"Non-regular working path":"Working file absent";
        boolean editable=Files.isRegularFile(working,LinkOption.NOFOLLOW_LINKS)&&sides.stream().allMatch(Side::text)&&Files.size(working)<=1024*1024;
        if(editable){byte[] bytes=Files.readAllBytes(working);for(byte value:bytes)if(value==0){editable=false;break;}if(editable)try{StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes));}catch(CharacterCodingException binary){editable=false;}}
        current(state,stopped);return new Conflict(state,path,sides.get(0),sides.get(1),sides.get(2),disk,fileState,editable);
    }
    Plan prepare(State state,String source,BooleanSupplier stopped)throws IOException,InterruptedException{
        current(state,stopped);if(state.active())throw GitReadContext.invalid("Finish the current Git operation before starting Merge");if(state.snapshot().truncated())throw GitReadContext.invalid("Status is incomplete; increase the entry limit");
        if(state.snapshot().entries().stream().anyMatch(e->!e.untracked()))throw GitReadContext.invalid("Commit or stash tracked saved changes before Merge");
        if(source.isBlank()||source.length()>4096||source.charAt(0)=='-'||source.chars().anyMatch(c->c<32||c==127))throw GitReadContext.invalid("Choose a ref or commit to merge");
        var read=reader(state.snapshot().location(),stopped);String oid=GitReadContext.utf8(read.query(true,"rev-parse","--verify","--end-of-options",source+"^{commit}")).strip();
        if(state.snapshot().head().objectId().isEmpty())throw GitReadContext.invalid("Create the first commit before Merge");
        var list=GitLocalOperation.checkoutPaths(read,state.snapshot().head().objectId(),oid);
        GitLocalOperation.protectCheckout(read,list);
        String working=workingVersion(read,list);current(state,stopped);return new Plan(state,Action.START,source,oid,list,working,null,null);
    }
    Plan control(State state,Action action,BooleanSupplier stopped)throws IOException,InterruptedException{
        current(state,stopped);if(action==Action.CONTINUE&&!state.canContinue()||action==Action.SKIP&&!state.canSkip()||action==Action.ABORT&&!state.canAbort()||!Set.of(Action.CONTINUE,Action.SKIP,Action.ABORT).contains(action))throw GitReadContext.invalid("This action does not apply to the observed Git operation");
        if(action==Action.CONTINUE&&state.kind()==Kind.MERGE)throw GitReadContext.invalid("Complete Merge with the ordinary Commit form");
        if(state.snapshot().truncated())throw GitReadContext.invalid("Status is incomplete; increase the entry limit");var paths=new LinkedHashSet<>(state.conflicts());for(var entry:state.snapshot().entries())paths.add(entry.path());
        var read=reader(state.snapshot().location(),stopped);String version="";if(state.kind()==Kind.AM){var pending=amInputs(state,action,read);version=pending.version();paths.addAll(pending.paths());new GitPatchTransfer(service,process,timeout,writeTimeout).protectCheckout(read,pending.paths());}return new Plan(state,action,"",version,List.copyOf(paths),workingVersion(read,List.copyOf(paths)),null,null);
    }
    private GitPatchTransfer.Pending amInputs(State state,Action action,GitReadContext read)throws IOException,InterruptedException {
        if(action!=Action.ABORT)return new GitPatchTransfer(service,process,timeout,writeTimeout).pending(read);
        var paths=new LinkedHashSet<GitPath>(state.conflicts());for(var c:GitTreeReader.changes(read,state.snapshot().head().objectId(),state.originalHead(),5001).changes()){if(c.beforePath()!=null)paths.add(c.beforePath());if(c.afterPath()!=null)paths.add(c.afterPath());}
        if(paths.size()>5000)throw GitReadContext.invalid("AM Abort exceeds 5000 affected paths");return new GitPatchTransfer.Pending("",List.copyOf(paths));
    }
    Plan resolve(Conflict conflict,Choice choice,BooleanSupplier stopped)throws IOException,InterruptedException{
        current(conflict.state(),stopped);if(conflict.sides().stream().anyMatch(side->side.mode().equals("160000")))throw GitReadContext.invalid("Submodule conflict: use external Git; the nested repository is kept");var actual=conflict(conflict.state(),conflict.path(),stopped);if(!actual.diskVersion().equals(conflict.diskVersion()))throw GitReadContext.changed("Saved conflict result changed; Refresh before resolving");
        if(choice==Choice.CURRENT&&!conflict.current().present()||choice==Choice.INCOMING&&!conflict.incoming().present())throw GitReadContext.invalid("This side is absent; choose Delete or the existing side explicitly");
        if(choice==Choice.SAVED&&!Files.isRegularFile(workingPath(reader(conflict.state().snapshot().location(),stopped),conflict.path()),LinkOption.NOFOLLOW_LINKS))throw GitReadContext.invalid("Save an ordinary result file, or choose a file decision");
        String expected=choice==Choice.CURRENT?conflict.current().objectId():choice==Choice.INCOMING?conflict.incoming().objectId():"";
        if(choice==Choice.SAVED){var read=reader(conflict.state().snapshot().location(),stopped);String name=conflict.path().utf8().orElseThrow();expected=GitReadContext.utf8(read.query(true,"hash-object","--path="+name,"--",name)).strip();if(!expected.matches("[0-9a-f]{40}|[0-9a-f]{64}"))throw GitReadContext.invalid("Cannot determine saved result object");}
        return new Plan(conflict.state(),Action.RESOLVE,"",expected,List.of(conflict.path()),workingVersion(reader(conflict.state().snapshot().location(),stopped),List.of(conflict.path())),conflict,choice);
    }
    private Path workingPath(GitReadContext read,GitPath path)throws IOException{
        return GitWorkingFiles.path(read,path);
    }
    private String diskVersion(GitReadContext read,GitPath path)throws IOException,InterruptedException{
        return GitWorkingFiles.contentFingerprint(read,path,64*1024*1024);
    }
    String workingVersion(GitReadContext read,List<GitPath> paths)throws IOException,InterruptedException{
        return GitWorkingFiles.version(read,paths,64*1024*1024);
    }
    RepositoryWrite.Result write(Plan plan,RepositoryOperation.Monitor monitor,BooleanSupplier stopped){
        monitor.phase(RepositoryOperation.Phase.QUEUED);long deadline=System.nanoTime()+writeTimeout;boolean[] attempted={false};String[] report={""};
        try{return GitWriteCoordinator.run(Path.of(URI.create(plan.location().commonDirectory())),deadline,stopped,()->{
            current(plan.before(),stopped);var read=reader(plan.location(),stopped);
            if(plan.before().kind()==Kind.AM&&plan.action()!=Action.RESOLVE){var pending=amInputs(plan.before(),plan.action(),read);if(!pending.version().equals(plan.sourceId()))throw GitReadContext.changed("Remaining AM messages changed after Review");new GitPatchTransfer(service,process,timeout,writeTimeout).protectCheckout(read,pending.paths());}
            if(!workingVersion(read,plan.paths()).equals(plan.workingVersion()))throw GitReadContext.changed("Working files changed after Review");
            var args=new ArrayList<>(List.of("-c","merge.autoStash=false","-c","rebase.autoStash=false","-c","core.editor=true","-c","sequence.editor=true"));byte[] input=new byte[0];
            if(plan.action()==Action.START){String oid=GitReadContext.utf8(read.query(true,"rev-parse","--verify","--end-of-options",plan.sourceRef()+"^{commit}")).strip();if(!oid.equals(plan.sourceId()))throw GitReadContext.changed("Merge source moved; Review again");GitLocalOperation.protectCheckout(read,plan.paths());args.addAll(List.of("merge","--ff","--no-commit","--no-edit","--no-autostash","--no-overwrite-ignore","--",oid));}
            else if(plan.action()==Action.RESOLVE){var path=plan.conflict().path();workingPath(read,path);input=Arrays.copyOf(path.bytes(),path.bytes().length+1);
                if(plan.choice()==Choice.CURRENT||plan.choice()==Choice.INCOMING){var checkout=new ArrayList<>(args);checkout.addAll(List.of("--literal-pathspecs","checkout",plan.choice()==Choice.CURRENT?"--ours":"--theirs","--pathspec-from-file=-","--pathspec-file-nul"));attempted[0]=true;monitor.phase(RepositoryOperation.Phase.RUNNING);var output=process.checkout(read,plan.paths(),()->{current(plan.before(),stopped);if(!workingVersion(read,plan.paths()).equals(plan.workingVersion()))throw GitReadContext.changed("Working files changed after Review");},checkout,input,deadline,stopped,monitor);if(output.exitCode()!=0)throw GitReadContext.invalid(GitNetworkSecrets.display(GitReadContext.utf8(output.stderr())));}
                args.add("--literal-pathspecs");args.add(plan.choice()==Choice.DELETE?"rm":"add");if(plan.choice()==Choice.DELETE)args.add("--force");args.addAll(List.of("--pathspec-from-file=-","--pathspec-file-nul"));
            }else{String command=switch(plan.before().kind()){case MERGE->"merge";case REBASE->"rebase";case AM->"am";case CHERRY_PICK->"cherry-pick";case REVERT->"revert";default->throw GitReadContext.invalid("No owned Git operation");};args.addAll(List.of(command,"--"+plan.action().name().toLowerCase(Locale.ROOT)));}
            attempted[0]=true;monitor.phase(RepositoryOperation.Phase.RUNNING);var output=plan.action()==Action.RESOLVE&&plan.choice()!=Choice.DELETE?process.write(read.root(),args,input,null,deadline,stopped,monitor):process.checkout(read,plan.paths(),()->{current(plan.before(),stopped);if(!workingVersion(read,plan.paths()).equals(plan.workingVersion()))throw GitReadContext.changed("Working files changed after Review");},args,input,deadline,stopped,monitor);report[0]=GitNetworkSecrets.display(GitReadContext.utf8(output.stderr())+GitReadContext.utf8(output.stdout()));monitor.phase(RepositoryOperation.Phase.RECONCILING);var checked=check(plan,"");boolean success=checked.outcome()==RepositoryStage.Outcome.APPLIED&&(plan.before().kind()!=Kind.AM||output.exitCode()==0)&&!stopped.getAsBoolean();
            return new RepositoryWrite.Result(checked.outcome(),checked.snapshot(),checked.token(),(success?plan.label()+" · ":report[0]+" · ")+checked.message(),checked.objectId(),stopped.getAsBoolean(),success,checked.items());
        });}catch(IOException|InterruptedException|RuntimeException failure){boolean interrupted=Thread.interrupted();try{
            if(!attempted[0])return new RepositoryWrite.Result(RepositoryStage.Outcome.UNCHANGED,null,"",GitNetworkSecrets.display(failure.getMessage()==null?"Merge request refused":failure.getMessage()),"",stopped.getAsBoolean()||interrupted,false,List.of());
            var checked=check(plan,"");return new RepositoryWrite.Result(checked.outcome(),checked.snapshot(),checked.token(),GitNetworkSecrets.display(failure.getMessage()==null?"Merge interrupted":failure.getMessage())+" · "+checked.message(),checked.objectId(),stopped.getAsBoolean()||interrupted,false,checked.items());
        }finally{if(interrupted)Thread.currentThread().interrupt();}}finally{monitor.phase(RepositoryOperation.Phase.FINISHED);}
    }
    private static String withoutPath(String manifest,GitPath path){
        byte[] bytes=Base64.getDecoder().decode(manifest);var out=new ByteArrayOutputStream();int start=0;
        for(int end=0;end<bytes.length;end++)if(bytes[end]==0){int tab=start;while(tab<end&&bytes[tab]!='\t')tab++;if(tab==end||!Arrays.equals(Arrays.copyOfRange(bytes,tab+1,end),path.bytes()))out.write(bytes,start,end-start+1);start=end+1;}
        return Base64.getEncoder().encodeToString(out.toByteArray());
    }
    RepositoryWrite.Result check(Plan plan,String token){
        boolean interrupted=Thread.interrupted();try{
            var snapshot=snapshot(plan.location(),()->false);var after=state(new RepositoryBranches.Request(snapshot.location(),snapshot.head()),()->false);boolean applied;
            if(plan.action()==Action.START)applied=after.kind()==Kind.MERGE&&after.incoming().contains(plan.sourceId())||after.kind()==Kind.NONE&&reader(plan.location(),()->false).run(true,"merge-base","--is-ancestor",plan.sourceId(),snapshot.head().objectId()).exitCode()==0;
            else if(plan.action()==Action.RESOLVE){
                var read=reader(plan.location(),()->false);String entry=GitReadContext.utf8(read.query(true,"--literal-pathspecs","ls-files","--stage","-z","--",plan.conflict().path().utf8().orElseThrow()));
                applied=!after.conflicts().contains(plan.conflict().path())&&(plan.choice()==Choice.DELETE?entry.isEmpty()&&!Files.exists(workingPath(read,plan.conflict().path()),LinkOption.NOFOLLOW_LINKS):entry.startsWith("100644 "+plan.sourceId()+" 0\t")||entry.startsWith("100755 "+plan.sourceId()+" 0\t")||entry.startsWith("120000 "+plan.sourceId()+" 0\t"));
                if(!withoutPath(plan.before().indexManifest(),plan.conflict().path()).equals(withoutPath(after.indexManifest(),plan.conflict().path())))applied=false;
            }
            else if(plan.action()==Action.ABORT)applied=after.kind()==Kind.NONE&&after.conflicts().isEmpty()&&snapshot.head().objectId().equals(plan.before().originalHead())&&(plan.before().originalRef().isEmpty()?snapshot.head().kind()==RepositorySnapshot.HeadKind.DETACHED:snapshot.head().kind()==RepositorySnapshot.HeadKind.BRANCH&&plan.before().originalRef().equals("refs/heads/"+snapshot.head().name()));
            else if(plan.before().kind()==Kind.AM)applied=after.kind()==Kind.NONE;
            else applied=!after.version().equals(plan.before().version())&&(after.kind()==Kind.NONE||after.kind()==plan.before().kind());
            var outcome=applied?RepositoryStage.Outcome.APPLIED:after.version().equals(plan.before().version())?RepositoryStage.Outcome.UNCHANGED:RepositoryStage.Outcome.CHANGED;
            String message=after.label()+" · "+after.conflicts().size()+" unresolved path(s) · HEAD @"+snapshot.head().objectId();
            return new RepositoryWrite.Result(outcome,snapshot,after.version(),message,snapshot.head().objectId(),false,applied,List.of());
        }catch(IOException|InterruptedException|RuntimeException failure){return RepositoryWrite.Result.unknown("Operation result is unknown; Check result before retrying");}finally{if(interrupted)Thread.currentThread().interrupt();}
    }
}
