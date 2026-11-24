package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryBisect.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Manual native bisect: captured bounds/operation state, protected checkouts and explicit Reset. */
final class GitBisect extends GitLocalOperation<Plan> {
    GitBisect(GitCliRepositoryService service,GitProcess process,long timeout,long writeTimeout){super(service,process,timeout,writeTimeout);}
    State bisect(RepositoryBranches.Request context,BooleanSupplier stop)throws IOException,InterruptedException {
        var operation=state(context,stop);var read=read(context.location(),stop);var metadata=GitMerge.metadata(read);var refs=refs(read);boolean active=metadata.containsKey("BISECT_START");
        String original=active?metadata.get("BISECT_START").strip():operation.snapshot().head().kind()==RepositorySnapshot.HeadKind.BRANCH?"refs/heads/"+operation.snapshot().head().name():operation.snapshot().head().objectId();
        if(!original.startsWith("refs/heads/")&&refs.containsKey("refs/heads/"+original))original="refs/heads/"+original;
        String originalId="";if(!original.isBlank()){var resolved=read.run(true,"rev-parse","--verify","--end-of-options",original+"^{commit}");if(resolved.exitCode()==0)originalId=GitReadContext.utf8(resolved.stdout()).strip();}
        String[] terms=metadata.getOrDefault("BISECT_TERMS","bad\ngood\n").split("\n");String badTerm=terms.length>0?terms[0]:"bad",goodTerm=terms.length>1?terms[1]:"good";
        if(!badTerm.matches("[A-Za-z][A-Za-z0-9-]*")||!goodTerm.matches("[A-Za-z][A-Za-z0-9-]*"))throw GitReadContext.invalid("Unsupported native Bisect terms");
        var good=new ArrayList<String>();var skipped=new ArrayList<String>();String bad=refs.getOrDefault("refs/bisect/"+badTerm,"");
        for(var entry:refs.entrySet()){if(entry.getKey().startsWith("refs/bisect/"+goodTerm+"-"))good.add(entry.getValue());if(entry.getKey().startsWith("refs/bisect/skip-"))skipped.add(entry.getValue());}
        var log=metadata.getOrDefault("BISECT_LOG","").lines().toList();String found="",prefix="# first "+badTerm+" commit: [",quotedPrefix="# first '"+badTerm+"' commit: [";
        // Native Git versions write the term either bare or in single quotes.
        for(String line:log) {
            int start=line.startsWith(prefix)?prefix.length():line.startsWith(quotedPrefix)?quotedPrefix.length():-1;
            if(start<0)continue;int end=line.indexOf(']',start);if(end>start)found=line.substring(start,end);
        }
        var details=new ArrayList<String>();details.add(active?"Manual Bisect is active":"No active Bisect");details.add("Current: "+operation.snapshot().head().objectId());details.add("Return: "+original+" @"+originalId);
        if(!bad.isBlank())details.add(badTerm+": "+bad);for(String id:good)details.add(goodTerm+": "+id);for(String id:skipped)details.add("Skipped: "+id);if(!found.isBlank())details.add("First "+badTerm+" commit: "+found);details.addAll(log);
        return new State(operation,active,hash(operation.version()+refs+metadata),original,originalId,bad,good,skipped,goodTerm,badTerm,found,details);
    }
    private State bisect(RepositorySnapshot.Location location,BooleanSupplier stop)throws IOException,InterruptedException{return bisect(context(location,stop),stop);}
    private List<GitPath> possiblePaths(GitReadContext read,String bad,List<String> good,String original)throws IOException,InterruptedException {
        var paths=new LinkedHashSet<GitPath>();var ids=new ArrayList<String>();
        if(!bad.isBlank()&&!good.isEmpty()) {
            for(String id:good)if(read.run(true,"merge-base","--is-ancestor",id,bad).exitCode()!=0)throw GitReadContext.invalid("Choose good revisions that are ancestors of bad");
            var args=new ArrayList<>(List.of("rev-list","--max-count=5001",bad,"--not"));args.addAll(good);args.add("--");ids.addAll(GitReadContext.utf8(read.query(true,args.toArray(String[]::new))).lines().toList());
            if(ids.size()>5000)throw GitReadContext.invalid("Bisect checkout preview supports up to 5000 candidate commits");
        }
        if(!ids.isEmpty()) {
            var output=process.readInput(read.root(),List.of("diff-tree","--stdin","--root","--no-commit-id","--raw","--no-abbrev","--no-renames","-r","-m","-z"),(String.join("\n",ids)+"\n").getBytes(StandardCharsets.US_ASCII),System.nanoTime()+timeout,read.cancelled);
            if(output.exitCode()!=0)throw GitReadContext.invalid("Cannot inspect candidate checkout paths");
            var changes=GitBranchRecords.changes(output.stdout(),Integer.MAX_VALUE);
            for(var c:changes.changes()){if(c.beforeMode().equals("160000")||c.afterMode().equals("160000"))throw GitReadContext.invalid("Bisect across submodule changes needs external Git");if(c.beforePath()!=null)paths.add(c.beforePath());if(c.afterPath()!=null)paths.add(c.afterPath());}
        }
        String head=GitReadContext.utf8(read.query(true,"rev-parse","--verify","HEAD")).strip();
        for(String target:List.of(bad,original))if(!target.isBlank())for(var c:GitTreeReader.changes(read,head,target,5001).changes()){if(c.beforeMode().equals("160000")||c.afterMode().equals("160000"))throw GitReadContext.invalid("Bisect across submodule changes needs external Git");if(c.beforePath()!=null)paths.add(c.beforePath());if(c.afterPath()!=null)paths.add(c.afterPath());}
        if(paths.size()>5000)throw GitReadContext.invalid("Bisect checkout affects more than 5000 paths");return List.copyOf(paths);
    }
    Plan prepare(Spec spec,BooleanSupplier stop)throws IOException,InterruptedException {
        var state=bisect(spec.context(),stop);var before=state.operation();
        if(before.snapshot().head().objectId().isBlank())throw GitReadContext.invalid("Create the first commit before Bisect");
        if(before.active()&&before.kind()!=RepositoryMerge.Kind.BISECT)throw GitReadContext.invalid("Finish the current Git operation before Bisect");
        if(before.snapshot().entries().stream().anyMatch(e->!e.untracked()))throw GitReadContext.invalid("Commit or stash saved tracked changes before a Bisect checkout");
        var read=read(spec.context().location(),stop);String goodId="",badId="";var goods=new ArrayList<>(state.good());String bad=state.bad();
        if(spec.action()==Action.START) {
            if(state.active())throw GitReadContext.invalid("Bisect is already active; Reset before starting another");goodId=resolve(read,spec.good());badId=resolve(read,spec.bad());if(goodId.equals(badId))throw GitReadContext.invalid("Good and bad revisions must differ");bad=badId;goods=new ArrayList<>(List.of(goodId));
        }else {
            if(!state.active())throw GitReadContext.invalid("No active Bisect; Start first");
            if(!state.found().isBlank()&&spec.action()!=Action.RESET)throw GitReadContext.invalid("Bisect found the revision; Reset before another mark");
            if(spec.action()==Action.GOOD)goods.add(before.snapshot().head().objectId());if(spec.action()==Action.BAD)bad=before.snapshot().head().objectId();
        }
        if(state.originalId().isBlank())throw GitReadContext.invalid("Original checkout is unavailable; restore its ref before Reset");
        var paths=possiblePaths(read,spec.action()==Action.RESET?"":bad,spec.action()==Action.RESET?List.of():goods,state.originalId());protectCheckout(read,paths);var lease=lease(before,paths,stop);
        var details=new ArrayList<String>();details.add("Current @"+before.snapshot().head().objectId());details.add("Return: "+state.original()+" @"+state.originalId());
        if(spec.action()==Action.START){details.add("Good @"+goodId);details.add("Bad @"+badId);}else if(spec.action()!=Action.RESET)details.add("Mark current revision: "+spec.action().name().toLowerCase(Locale.ROOT));
        details.add("Native Git chooses the next candidate; test it manually, then mark Good / Bad / Skip.");details.add("Tracked checkout paths: "+paths.size());
        return new Plan(spec,lease,state,goodId,badId,state.version(),details);
    }
    @Override void validate(Plan plan,GitReadContext read,BooleanSupplier stop)throws IOException,InterruptedException {
        if(!bisect(plan.location(),stop).version().equals(plan.state().version()))throw GitReadContext.changed("Bisect state changed; Review again");
        if(plan.spec().action()==Action.START&&(!resolve(read,plan.spec().good()).equals(plan.goodId())||!resolve(read,plan.spec().bad()).equals(plan.badId())))throw GitReadContext.changed("Bisect bounds moved; Review again");protectCheckout(read,plan.lease().paths());
    }
    @Override GitProcess.Output execute(Plan plan,GitReadContext read,long deadline,BooleanSupplier stop,RepositoryOperation.Monitor monitor)throws IOException,InterruptedException {
        var args=new ArrayList<>(List.of("-c","submodule.recurse=false","bisect"));
        switch(plan.spec().action()) {case START->args.addAll(List.of("start",plan.badId(),plan.goodId(),"--"));case GOOD->args.add(plan.state().goodTerm());case BAD->args.add(plan.state().badTerm());case SKIP->args.add("skip");case RESET->args.add("reset");}
        return process.checkout(read,plan.lease().paths(),()->{current(plan.lease(),stop);validate(plan,read,stop);},args,new byte[0],deadline,stop,monitor);
    }
    @Override String domain(Plan plan,GitReadContext read)throws IOException,InterruptedException{return bisect(plan.location(),read.cancelled).version();}
    @Override boolean expected(Plan plan,Observed now)throws IOException,InterruptedException {
        var after=bisect(plan.location(),()->false);var previous=new TreeMap<>(plan.lease().refs());var actual=new TreeMap<>(now.refs());previous.keySet().removeIf(k->k.startsWith("refs/bisect/"));actual.keySet().removeIf(k->k.startsWith("refs/bisect/"));if(!previous.equals(actual))return false;
        if(now.state().snapshot().entries().stream().anyMatch(e->!e.untracked()))return false;
        if(!now.state().snapshot().entries().stream().filter(RepositorySnapshot.Entry::untracked).toList().equals(plan.lease().before().snapshot().entries().stream().filter(RepositorySnapshot.Entry::untracked).toList()))return false;
        if(plan.spec().action()==Action.RESET)return !after.active()&&now.state().kind()==RepositoryMerge.Kind.NONE&&now.state().snapshot().head().objectId().equals(plan.state().originalId())&&(plan.state().original().startsWith("refs/heads/")?now.state().snapshot().head().kind()==RepositorySnapshot.HeadKind.BRANCH&&plan.state().original().equals("refs/heads/"+now.state().snapshot().head().name()):now.state().snapshot().head().kind()==RepositorySnapshot.HeadKind.DETACHED);
        return after.active()&&now.state().kind()==RepositoryMerge.Kind.BISECT&&!after.version().equals(plan.state().version());
    }
    @Override String description(Plan plan,Observed now){try{var state=bisect(plan.location(),()->false);return plan.label()+" · "+(!state.found().isBlank()?"First "+state.badTerm()+" commit @"+state.found():state.active()?"Test current revision @"+now.state().snapshot().head().objectId():"Returned to "+now.state().snapshot().head().label());}catch(IOException|InterruptedException failure){return super.description(plan,now);}}
}
