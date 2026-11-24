package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryBisectRun.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Test exits select native marks; a stopped test never marks a candidate or resets history. */
final class GitBisectRun extends GitLocalOperation<Plan> {
    GitBisectRun(GitCliRepositoryService service,GitProcess process,long timeout,long writeTimeout){super(service,process,timeout,Math.max(writeTimeout,java.util.concurrent.TimeUnit.HOURS.toNanos(1)));}
    Plan prepare(Spec spec,BooleanSupplier stop)throws IOException,InterruptedException {
        if(spec.command().isBlank()||spec.command().length()>4096||spec.command().indexOf('\0')>=0)throw GitReadContext.invalid("Enter an explicit shell test command within 4096 characters");
        if(spec.testTimeoutSeconds()<1||spec.testTimeoutSeconds()>600||spec.maximumSteps()<1||spec.maximumSteps()>256)throw GitReadContext.invalid("Choose 1–600 seconds per test and 1–256 steps");
        if(!Files.isExecutable(Path.of("/usr/bin/setsid")))throw GitReadContext.invalid("Automatic Bisect needs setsid to stop its test process group");
        var tool=new GitBisect(service,process,timeout,writeTimeout);var state=tool.bisect(spec.context(),stop);
        if(!state.active()||!state.found().isEmpty())throw GitReadContext.invalid("Start a manual Bisect with good/bad revisions before running tests");
        var preview=tool.prepare(new RepositoryBisect.Spec(spec.context(),RepositoryBisect.Action.SKIP,"",""),stop);
        Path folder=directory(spec);if(!Files.isDirectory(folder))throw GitReadContext.invalid("Choose an existing test folder");
        return new Plan(spec,preview.lease(),state,state.version(),List.of("Command: "+spec.command(),"Folder: "+folder,
            "Per-test timeout: "+spec.testTimeoutSeconds()+" s · maximum steps: "+spec.maximumSteps(),
            "Exit 0 good · 1–127 bad · 125 skip · 128–255 stop without a mark",
            "Tests may write files · tracked changes or checkout obstructions pause the run",
            "Stop terminates the owned test process group · Reset remains an explicit action"));
    }
    private static Path directory(Spec spec)throws IOException {
        Path root=Path.of(java.net.URI.create(spec.context().location().workTree())).toRealPath();
        Path folder=spec.directory().isBlank()?root:external(spec.directory());
        if(!folder.startsWith(root)||!folder.toRealPath().equals(folder))throw GitReadContext.invalid("Test folder must be a physical directory inside the worktree");
        return folder;
    }
    @Override void validate(Plan plan,GitReadContext read,BooleanSupplier stop)throws IOException,InterruptedException {
        if(!new GitBisect(service,process,timeout,writeTimeout).bisect(context(plan.location(),stop),stop).version().equals(plan.state().version()))throw GitReadContext.changed("Bisect changed after Review");directory(plan.spec());
    }
    private void log(RepositoryOperation.Monitor monitor,String text){byte[] bytes=(text+"\n").getBytes(StandardCharsets.UTF_8);monitor.output(RepositoryOperation.Stream.STDOUT,bytes,0,bytes.length);}
    @Override GitProcess.Output execute(Plan plan,GitReadContext read,long deadline,BooleanSupplier stop,RepositoryOperation.Monitor monitor)throws IOException,InterruptedException {
        var tool=new GitBisect(service,process,timeout,writeTimeout);Path folder=directory(plan.spec());var originalRefs=new TreeMap<>(refs(read));originalRefs.keySet().removeIf(k->k.startsWith("refs/bisect/"));
        for(int step=0;step<plan.spec().maximumSteps();step++) {
            GitWriteCoordinator.check(deadline,stop);var context=context(plan.location(),stop);var state=tool.bisect(context,stop);
            if(!state.active())throw GitReadContext.changed("Bisect ended outside the run; no test started");
            if(!state.found().isEmpty())return new GitProcess.Output(0,("First "+state.badTerm()+" commit @"+state.found()).getBytes(StandardCharsets.UTF_8),new byte[0]);
            // Reuse all manual checkout/ignored-file protections before starting each test.
            tool.prepare(new RepositoryBisect.Spec(context,RepositoryBisect.Action.SKIP,"",""),stop);
            log(monitor,"Bisect test "+(step+1)+" @"+context.head().objectId()+" · "+plan.spec().command());
            var tested=process.test(folder,plan.spec().command(),Math.min(deadline,System.nanoTime()+java.util.concurrent.TimeUnit.SECONDS.toNanos(plan.spec().testTimeoutSeconds())),stop,monitor);
            GitWriteCoordinator.check(deadline,stop);log(monitor,"Test exit "+tested.exitCode());
            if(tested.exitCode()<0||tested.exitCode()>127)return new GitProcess.Output(1,new byte[0],("Unknown/infrastructure exit "+tested.exitCode()+" · candidate was not marked").getBytes(StandardCharsets.UTF_8));
            var after=tool.bisect(context(plan.location(),stop),stop);var afterRefs=new TreeMap<>(refs(read(plan.location(),stop)));afterRefs.keySet().removeIf(k->k.startsWith("refs/bisect/"));
            if(!state.version().equals(after.version())||!originalRefs.equals(afterRefs))throw GitReadContext.changed("The test changed Git state; candidate was not marked");
            var action=tested.exitCode()==0?RepositoryBisect.Action.GOOD:tested.exitCode()==125?RepositoryBisect.Action.SKIP:RepositoryBisect.Action.BAD;
            var mark=tool.prepare(new RepositoryBisect.Spec(context(plan.location(),stop),action,"",""),stop);tool.current(mark.lease(),stop);var markRead=read(plan.location(),stop);tool.validate(mark,markRead,stop);
            var output=tool.execute(mark,markRead,deadline,stop,monitor);if(output.exitCode()!=0)return output;
        }
        var after=tool.bisect(context(plan.location(),stop),stop);
        return new GitProcess.Output(after.found().isEmpty()?1:0,new byte[0],(after.found().isEmpty()?"Maximum steps reached · inspect Bisect status, resume explicitly or Reset":"").getBytes(StandardCharsets.UTF_8));
    }
    @Override String domain(Plan plan,GitReadContext read)throws IOException,InterruptedException{return new GitBisect(service,process,timeout,writeTimeout).bisect(context(plan.location(),read.cancelled),read.cancelled).version();}
    @Override boolean expected(Plan plan,Observed now)throws IOException,InterruptedException {
        var before=new TreeMap<>(plan.lease().refs());var after=new TreeMap<>(now.refs());before.keySet().removeIf(k->k.startsWith("refs/bisect/"));after.keySet().removeIf(k->k.startsWith("refs/bisect/"));
        var state=new GitBisect(service,process,timeout,writeTimeout).bisect(context(plan.location(),()->false),()->false);
        return before.equals(after)&&state.active()&&!state.found().isEmpty()&&now.state().snapshot().entries().stream().noneMatch(e->!e.untracked());
    }
    @Override String description(Plan plan,Observed now){try{var state=new GitBisect(service,process,timeout,writeTimeout).bisect(context(plan.location(),()->false),()->false);return state.found().isEmpty()?"Automatic Bisect paused · inspect Details / Status · Reset returns to "+state.original():"First "+state.badTerm()+" commit @"+state.found();}catch(IOException|InterruptedException failed){return super.description(plan,now);}}
}
