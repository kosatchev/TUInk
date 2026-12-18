package dev.tuink.project.git.jvm;

import dev.tuink.project.git.GitPath;
import dev.tuink.project.git.RepositoryComparison;
import dev.tuink.project.git.RepositoryBranches;
import dev.tuink.project.git.RepositoryHistory;
import dev.tuink.project.git.RepositoryFileHistory;
import dev.tuink.project.git.RepositoryService;
import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositorySnapshot.Location;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/** Bounded system Git backend; linked worktree administration is discovered by Git itself. */
public final class GitCliRepositoryService implements RepositoryService {
    @Override public RepositorySubmodules.Result submodules(RepositoryBranches.Request context,BooleanSupplier stop){return localRead(()->new RepositorySubmodules.Ready(new GitSubmodules(this,process,timeoutNanos,writeTimeoutNanos,authentication).catalog(context,stop)),RepositorySubmodules.Failure::new);}
    @Override public RepositorySubmodules.Result prepareSubmodule(RepositorySubmodules.Spec spec,BooleanSupplier stop){return localRead(()->new RepositorySubmodules.Prepared(new GitSubmodules(this,process,timeoutNanos,writeTimeoutNanos,authentication).prepare(spec,stop)),RepositorySubmodules.Failure::new);}
    @Override public RepositoryLfs.Result lfs(RepositoryBranches.Request context,BooleanSupplier stop){return localRead(()->new RepositoryLfs.Ready(new GitLfs(this,process,timeoutNanos,writeTimeoutNanos,authentication).catalog(context,stop)),RepositoryLfs.Failure::new);}
    @Override public RepositoryLfs.Result prepareLfs(RepositoryLfs.Spec spec,BooleanSupplier stop){return localRead(()->new RepositoryLfs.Prepared(new GitLfs(this,process,timeoutNanos,writeTimeoutNanos,authentication).prepare(spec,stop)),RepositoryLfs.Failure::new);}
    @Override public RepositorySigning.Result signing(RepositoryBranches.Request context,BooleanSupplier stop){return localRead(()->new RepositorySigning.Ready(new GitSigning(this,process,timeoutNanos,writeTimeoutNanos).settings(context,stop)),RepositorySigning.Failure::new);}
    @Override public RepositorySigning.Result prepareSigning(RepositorySigning.Spec spec,BooleanSupplier stop){return localRead(()->new RepositorySigning.Prepared(new GitSigning(this,process,timeoutNanos,writeTimeoutNanos).prepare(spec,stop)),RepositorySigning.Failure::new);}
    @Override public RepositorySigning.Result verifySignature(RepositoryRefs.Target target,BooleanSupplier stop){return localRead(()->new RepositorySigning.Verified(new GitSigning(this,process,timeoutNanos,writeTimeoutNanos).verify(target,stop)),RepositorySigning.Failure::new);}
    @Override public RepositoryBisectRun.Result prepareBisectRun(RepositoryBisectRun.Spec spec,BooleanSupplier stop){return localRead(()->new RepositoryBisectRun.Prepared(new GitBisectRun(this,process,timeoutNanos,writeTimeoutNanos).prepare(spec,stop)),RepositoryBisectRun.Failure::new);}
    @Override public RepositoryChangedText.Result searchChangedText(RepositoryChangedText.Request request,BooleanSupplier stop){return localRead(()->new RepositoryChangedText.Ready(GitChangedText.search(process,timeoutNanos,request,stop)),RepositoryChangedText.Failure::new);}
    @FunctionalInterface private interface LocalRead<T>{T run()throws IOException,InterruptedException;}
    private <T>T localRead(LocalRead<T> job,java.util.function.BiFunction<Problem,String,T> failure){
        try{return job.run();}catch(InterruptedException stopped){Thread.currentThread().interrupt();return failure.apply(Problem.COMMAND_FAILED,"Local tool read cancelled");}
        catch(IOException|RuntimeException failed){return failure.apply(Problem.COMMAND_FAILED,GitNetworkSecrets.display(java.util.Objects.toString(failed.getMessage(),"Local tool unavailable")));}
    }
    @Override public dev.tuink.project.git.RepositoryBisect.StateResult bisectState(RepositoryBranches.Request context,BooleanSupplier stop){return localRead(()->new dev.tuink.project.git.RepositoryBisect.StateReady(new GitBisect(this,process,timeoutNanos,writeTimeoutNanos).bisect(context,stop)),dev.tuink.project.git.RepositoryBisect.Failure::new);}
    @Override public dev.tuink.project.git.RepositoryBisect.PlanResult prepareBisect(dev.tuink.project.git.RepositoryBisect.Spec spec,BooleanSupplier stop){return localRead(()->new dev.tuink.project.git.RepositoryBisect.PlanReady(new GitBisect(this,process,timeoutNanos,writeTimeoutNanos).prepare(spec,stop)),dev.tuink.project.git.RepositoryBisect.Failure::new);}
    @Override public dev.tuink.project.git.RepositoryIgnore.Result prepareIgnore(RepositoryBranches.Request context,GitPath selected,String rulesFile,BooleanSupplier stop){return localRead(()->new dev.tuink.project.git.RepositoryIgnore.Ready(GitIgnore.prepare(process,timeoutNanos,context,selected,rulesFile,stop)),dev.tuink.project.git.RepositoryIgnore.Failure::new);}
    @Override public dev.tuink.project.git.RepositoryPatchTransfer.PlanResult preparePatchTransfer(dev.tuink.project.git.RepositoryPatchTransfer.Spec spec,BooleanSupplier stop){return localRead(()->new dev.tuink.project.git.RepositoryPatchTransfer.PlanReady(new GitPatchTransfer(this,process,timeoutNanos,writeTimeoutNanos).prepare(spec,stop)),dev.tuink.project.git.RepositoryPatchTransfer.Failure::new);}
    @FunctionalInterface private interface WorktreeRead<T>{T run(GitWorktrees tool)throws IOException,InterruptedException;}
    private <T>T worktreeRead(WorktreeRead<T> job,java.util.function.BiFunction<Problem,String,T> failure){
        try{return job.run(new GitWorktrees(this,process,timeoutNanos,writeTimeoutNanos));}
        catch(InterruptedException stopped){Thread.currentThread().interrupt();return failure.apply(Problem.COMMAND_FAILED,"Worktree read cancelled");}
        catch(IOException|RuntimeException failed){return failure.apply(Problem.COMMAND_FAILED,GitNetworkSecrets.display(java.util.Objects.toString(failed.getMessage(),"Worktrees unavailable")));}
    }
    @Override public dev.tuink.project.git.RepositoryWorktrees.CatalogResult worktrees(RepositoryBranches.Request context,BooleanSupplier stop){return worktreeRead(t->new dev.tuink.project.git.RepositoryWorktrees.CatalogReady(t.catalog(context,stop)),dev.tuink.project.git.RepositoryWorktrees.Failure::new);}
    @Override public dev.tuink.project.git.RepositoryWorktrees.PlanResult prepareWorktree(dev.tuink.project.git.RepositoryWorktrees.Spec spec,BooleanSupplier stop){return worktreeRead(t->new dev.tuink.project.git.RepositoryWorktrees.PlanReady(t.prepare(spec,stop)),dev.tuink.project.git.RepositoryWorktrees.Failure::new);}
    private final GitInspect.BlameCache blameCache=new GitInspect.BlameCache();
    @FunctionalInterface private interface Inspection<T>{T read(GitInspect reader)throws IOException,InterruptedException;}
    private <T> T inspect(dev.tuink.project.git.RepositorySnapshot.Location location,BooleanSupplier cancelled,Inspection<T> action,
            java.util.function.BiFunction<Problem,String,T> failure) {
        try{return action.read(new GitInspect(new GitReadContext(process,timeoutNanos,location,cancelled,limits),limits.entries(),blameCache));}
        catch(GitProcess.Failure failed){return failure.apply(failed.problem,failed.getMessage());}
        catch(InterruptedException stopped){Thread.currentThread().interrupt();return failure.apply(Problem.COMMAND_FAILED,"Inspection cancelled");}
        catch(IOException|RuntimeException failed){return failure.apply(Problem.INVALID_RESPONSE,"Cannot inspect Git objects: "+safe(failed.getMessage()));}
    }
    @Override public dev.tuink.project.git.RepositoryInspect.DetailsResult details(dev.tuink.project.git.RepositoryRefs.Target target,BooleanSupplier cancelled){
        return inspect(target.location(),cancelled,r->new dev.tuink.project.git.RepositoryInspect.DetailsReady(r.details(target)),dev.tuink.project.git.RepositoryInspect.Failure::new);
    }
    @Override public dev.tuink.project.git.RepositoryInspect.CompareResult compareTrees(dev.tuink.project.git.RepositoryInspect.Compare request,BooleanSupplier cancelled){
        return inspect(request.context().location(),cancelled,r->new dev.tuink.project.git.RepositoryInspect.TreesReady(r.compare(request)),dev.tuink.project.git.RepositoryInspect.Failure::new);
    }
    @Override public dev.tuink.project.git.RepositoryInspect.FileResult compareTreeFile(dev.tuink.project.git.RepositoryInspect.TreeFile request,BooleanSupplier cancelled){
        return inspect(request.trees().request().context().location(),cancelled,r->new dev.tuink.project.git.RepositoryInspect.FileReady(r.file(request)),dev.tuink.project.git.RepositoryInspect.Failure::new);
    }
    @Override public dev.tuink.project.git.RepositoryInspect.BlameResult blame(dev.tuink.project.git.RepositoryInspect.BlameRequest request,BooleanSupplier cancelled){
        return inspect(request.context().location(),cancelled,r->new dev.tuink.project.git.RepositoryInspect.BlameReady(r.blame(request)),dev.tuink.project.git.RepositoryInspect.Failure::new);
    }
    @Override public dev.tuink.project.git.RepositoryInspect.VersionResult inspectVersion(dev.tuink.project.git.RepositoryInspect.VersionRequest request,BooleanSupplier cancelled){
        return inspect(request.target().location(),cancelled,r->new dev.tuink.project.git.RepositoryInspect.VersionReady(r.version(request)),dev.tuink.project.git.RepositoryInspect.Failure::new);
    }
    @Override public dev.tuink.project.git.RepositoryInspect.HeadFileResult headFile(RepositoryBranches.Request context,
            GitPath path, BooleanSupplier cancelled) {
        return inspect(context.location(), cancelled, reader -> reader.headFile(context, path), RepositoryInspect.Failure::new);
    }
    dev.tuink.project.git.RepositoryLimits readLimits() { return limits; }
    @FunctionalInterface private interface StashRead<T> { T run(GitStash stash) throws IOException, InterruptedException; }
    private <T> T stashRead(StashRead<T> operation, java.util.function.BiFunction<Problem,String,T> failure) {
        try { return operation.run(new GitStash(this,process,timeoutNanos,writeTimeoutNanos)); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return failure.apply(Problem.COMMAND_FAILED,"Stash read cancelled"); }
        catch (IOException | RuntimeException failed) { return failure.apply(Problem.COMMAND_FAILED,GitNetworkSecrets.display(failed.getMessage()==null?"Stash is unavailable":failed.getMessage())); }
    }
    @Override public dev.tuink.project.git.RepositoryStash.CatalogResult stashes(RepositoryBranches.Request context,BooleanSupplier cancelled) { return stashRead(r->new dev.tuink.project.git.RepositoryStash.CatalogReady(r.catalog(context,cancelled)),dev.tuink.project.git.RepositoryStash.Failure::new); }
    @Override public dev.tuink.project.git.RepositoryStash.ViewResult stashView(dev.tuink.project.git.RepositoryStash.Catalog catalog,dev.tuink.project.git.RepositoryStash.Entry entry,BooleanSupplier cancelled) { return stashRead(r->new dev.tuink.project.git.RepositoryStash.ViewReady(r.view(catalog,entry,cancelled)),dev.tuink.project.git.RepositoryStash.Failure::new); }
    @Override public dev.tuink.project.git.RepositoryStash.FileResult stashFile(dev.tuink.project.git.RepositoryStash.FileRequest request,BooleanSupplier cancelled) { return stashRead(r->new dev.tuink.project.git.RepositoryStash.FileReady(r.file(request,cancelled)),dev.tuink.project.git.RepositoryStash.Failure::new); }
    @Override public dev.tuink.project.git.RepositoryStash.PlanResult prepareStash(dev.tuink.project.git.RepositoryStash.Selection selection,BooleanSupplier cancelled) { return stashRead(r->new dev.tuink.project.git.RepositoryStash.PlanReady(r.prepare(selection,cancelled)),dev.tuink.project.git.RepositoryStash.Failure::new); }
    @FunctionalInterface private interface MergeRead<T>{T run(GitMerge merge)throws java.io.IOException,InterruptedException;}
    private <T> T mergeRead(MergeRead<T> operation,java.util.function.BiFunction<Problem,String,T> failure){
        try{return operation.run(new GitMerge(this,process,timeoutNanos,writeTimeoutNanos));}
        catch(InterruptedException stopped){Thread.currentThread().interrupt();return failure.apply(Problem.COMMAND_FAILED,"Git operation read cancelled");}
        catch(java.io.IOException|RuntimeException failed){return failure.apply(Problem.COMMAND_FAILED,GitNetworkSecrets.display(failed.getMessage()==null?"Git operation is unavailable":failed.getMessage()));}
    }
    @Override public dev.tuink.project.git.RepositoryMerge.StateResult mergeState(dev.tuink.project.git.RepositoryBranches.Request context,BooleanSupplier stopped){return mergeRead(r->new dev.tuink.project.git.RepositoryMerge.StateReady(r.state(context,stopped)),dev.tuink.project.git.RepositoryMerge.Failure::new);}
    @Override public dev.tuink.project.git.RepositoryMerge.ConflictResult mergeConflict(dev.tuink.project.git.RepositoryMerge.State state,dev.tuink.project.git.GitPath path,BooleanSupplier stopped){return mergeRead(r->new dev.tuink.project.git.RepositoryMerge.ConflictReady(r.conflict(state,path,stopped)),dev.tuink.project.git.RepositoryMerge.Failure::new);}
    @Override public dev.tuink.project.git.RepositoryMerge.PlanResult prepareMerge(dev.tuink.project.git.RepositoryMerge.State state,String source,BooleanSupplier stopped){return mergeRead(r->new dev.tuink.project.git.RepositoryMerge.PlanReady(r.prepare(state,source,stopped)),dev.tuink.project.git.RepositoryMerge.Failure::new);}
    @Override public dev.tuink.project.git.RepositoryMerge.PlanResult prepareMergeControl(dev.tuink.project.git.RepositoryMerge.State state,dev.tuink.project.git.RepositoryMerge.Action action,BooleanSupplier stopped){return mergeRead(r->new dev.tuink.project.git.RepositoryMerge.PlanReady(r.control(state,action,stopped)),dev.tuink.project.git.RepositoryMerge.Failure::new);}
    @Override public dev.tuink.project.git.RepositoryMerge.PlanResult prepareResolution(dev.tuink.project.git.RepositoryMerge.Conflict conflict,dev.tuink.project.git.RepositoryMerge.Choice choice,BooleanSupplier stopped){return mergeRead(r->new dev.tuink.project.git.RepositoryMerge.PlanReady(r.resolve(conflict,choice,stopped)),dev.tuink.project.git.RepositoryMerge.Failure::new);}
    @FunctionalInterface private interface RecoveryRead<T>{T run(GitRecovery recovery)throws java.io.IOException,InterruptedException;}
    private <T> T recoveryRead(RecoveryRead<T> operation,java.util.function.BiFunction<Problem,String,T> failure){
        try{return operation.run(new GitRecovery(this,process,timeoutNanos,writeTimeoutNanos));}
        catch(InterruptedException stopped){Thread.currentThread().interrupt();return failure.apply(Problem.COMMAND_FAILED,"Recovery read cancelled");}
        catch(java.io.IOException|RuntimeException failed){return failure.apply(Problem.COMMAND_FAILED,GitNetworkSecrets.display(failed.getMessage()==null?"Recovery is unavailable":failed.getMessage()));}
    }
    @Override public dev.tuink.project.git.RepositoryRecovery.CatalogResult reflog(RepositoryBranches.Request context,String ref,int limit,BooleanSupplier stopped){return recoveryRead(r->new dev.tuink.project.git.RepositoryRecovery.CatalogReady(r.reflog(context,ref,limit,stopped)),dev.tuink.project.git.RepositoryRecovery.Failure::new);}
    @Override public dev.tuink.project.git.RepositoryRecovery.PlanResult prepareReset(dev.tuink.project.git.RepositoryRecovery.Spec spec,BooleanSupplier stopped){return recoveryRead(r->new dev.tuink.project.git.RepositoryRecovery.PlanReady(r.prepare(spec,stopped)),dev.tuink.project.git.RepositoryRecovery.Failure::new);}
    @FunctionalInterface private interface RewriteRead<T>{T run(GitRewrite rewrite)throws java.io.IOException,InterruptedException;}
    private <T> T rewriteRead(RewriteRead<T> operation,java.util.function.BiFunction<Problem,String,T> failure){
        try{return operation.run(new GitRewrite(this,process,timeoutNanos,writeTimeoutNanos));}
        catch(InterruptedException stopped){Thread.currentThread().interrupt();return failure.apply(Problem.COMMAND_FAILED,"Replay read cancelled");}
        catch(java.io.IOException|RuntimeException failed){return failure.apply(Problem.COMMAND_FAILED,GitNetworkSecrets.display(failed.getMessage()==null?"Replay is unavailable":failed.getMessage()));}
    }
    @Override public dev.tuink.project.git.RepositoryRewrite.DraftResult rewriteDraft(dev.tuink.project.git.RepositoryRewrite.Spec spec,BooleanSupplier stopped){return rewriteRead(r->new dev.tuink.project.git.RepositoryRewrite.DraftReady(r.draft(spec,stopped)),dev.tuink.project.git.RepositoryRewrite.Failure::new);}
    @Override public dev.tuink.project.git.RepositoryRewrite.PlanResult prepareRewrite(dev.tuink.project.git.RepositoryRewrite.Draft draft,List<dev.tuink.project.git.RepositoryRewrite.Step> steps,BooleanSupplier stopped){return rewriteRead(r->new dev.tuink.project.git.RepositoryRewrite.PlanReady(r.prepare(draft,steps,stopped)),dev.tuink.project.git.RepositoryRewrite.Failure::new);}
    @Override public dev.tuink.project.git.RepositoryRewrite.ContinuationResult rewriteContinuation(dev.tuink.project.git.RepositoryMerge.State state,BooleanSupplier stopped){return rewriteRead(r->new dev.tuink.project.git.RepositoryRewrite.ContinuationReady(r.continuation(state,stopped)),dev.tuink.project.git.RepositoryRewrite.Failure::new);}
    @Override public dev.tuink.project.git.RepositoryRewrite.PlanResult prepareRewriteControl(dev.tuink.project.git.RepositoryMerge.State state,dev.tuink.project.git.RepositoryMerge.Action action,String message,BooleanSupplier stopped){return rewriteRead(r->new dev.tuink.project.git.RepositoryRewrite.PlanReady(r.control(state,action,message,stopped)),dev.tuink.project.git.RepositoryRewrite.Failure::new);}
    private final GitNetwork network;
    private volatile dev.tuink.project.git.RepositoryNetwork.Authentication authentication=dev.tuink.project.git.RepositoryNetwork.Authentication.NONE;
    private static boolean networkRequest(dev.tuink.project.git.RepositoryWrite.Request request){return request instanceof dev.tuink.project.git.RepositoryNetwork.Plan||request instanceof dev.tuink.project.git.RepositoryNetwork.Change||request instanceof dev.tuink.project.git.RepositoryNetwork.Creation;}
    @Override public void networkAuthentication(dev.tuink.project.git.RepositoryNetwork.Authentication authentication){this.authentication=java.util.Objects.requireNonNull(authentication);}
    @Override public java.util.List<String> authenticationTerminalCommand(long prompt){return GitAskpass.terminalCommand(prompt);}
    @Override public dev.tuink.project.git.RepositoryNetwork.CatalogResult remotes(dev.tuink.project.git.RepositoryBranches.Request context,BooleanSupplier cancelled){
        try{return new dev.tuink.project.git.RepositoryNetwork.CatalogReady(network.catalog(context,cancelled));}
        catch(InterruptedException stopped){Thread.currentThread().interrupt();return new dev.tuink.project.git.RepositoryNetwork.Failure(Problem.COMMAND_FAILED,"Remote discovery cancelled");}
        catch(java.io.IOException|RuntimeException failure){return new dev.tuink.project.git.RepositoryNetwork.Failure(Problem.COMMAND_FAILED,GitNetworkSecrets.display(failure.getMessage()==null?"Remotes unavailable":failure.getMessage()));}
    }
    @Override public dev.tuink.project.git.RepositoryNetwork.PlanResult prepareNetwork(dev.tuink.project.git.RepositoryNetwork.Selection selection,dev.tuink.project.git.RepositoryNetwork.Authentication authentication,BooleanSupplier cancelled){
        try{return new dev.tuink.project.git.RepositoryNetwork.PlanReady(network.prepare(selection,authentication,cancelled));}
        catch(InterruptedException stopped){Thread.currentThread().interrupt();return new dev.tuink.project.git.RepositoryNetwork.Failure(Problem.COMMAND_FAILED,"Network preparation cancelled");}
        catch(java.io.IOException|RuntimeException failure){return new dev.tuink.project.git.RepositoryNetwork.Failure(Problem.COMMAND_FAILED,GitNetworkSecrets.display(failure.getMessage()==null?"Network preview unavailable":failure.getMessage()));}
    }
    @Override public dev.tuink.project.git.RepositoryWrite.Result networkWrite(dev.tuink.project.git.RepositoryWrite.Request request,dev.tuink.project.git.RepositoryNetwork.Authentication authentication,dev.tuink.project.git.RepositoryOperation.Monitor monitor,BooleanSupplier cancelled){return networkRequest(request)?GitNativeCheckout.result(request,()->network.write(request,authentication,monitor,cancelled)):write(request,monitor,cancelled);}
    @Override public dev.tuink.project.git.RepositoryWrite.Result checkNetwork(dev.tuink.project.git.RepositoryWrite.Request request,String token,dev.tuink.project.git.RepositoryNetwork.Authentication authentication){return GitNativeCheckout.result(request,()->networkRequest(request)?network.check(request,token,authentication):checkWrite(request,token));}
    private static final Pattern VERSION = Pattern.compile("git version ([0-9]+)\\.([0-9]+).*", Pattern.DOTALL);
    private final GitProcess process;
    private final long timeoutNanos;
    private final long writeTimeoutNanos;
    private volatile dev.tuink.project.git.RepositoryLimits limits;
    private final GitFileHistoryTraversal.Cache fileHistoryCache = new GitFileHistoryTraversal.Cache();
    public GitCliRepositoryService() { this("git", System.getenv(), Duration.ofSeconds(20), Duration.ofMinutes(5), 4 * 1024 * 1024, 64 * 1024, 5000); }
    GitCliRepositoryService(String executable, Map<String, String> environment, Duration timeout,
        int stdoutLimit, int stderrLimit, int maximumEntries) {
        this(executable, environment, timeout, timeout, stdoutLimit, stderrLimit, maximumEntries);
    }
    private GitCliRepositoryService(String executable, Map<String, String> environment, Duration timeout, Duration writeTimeout,
        int stdoutLimit, int stderrLimit, int maximumEntries) {
        if (timeout.isZero() || timeout.isNegative() || timeout.compareTo(Duration.ofMinutes(5)) > 0 || maximumEntries < 1)
            throw new IllegalArgumentException("Invalid repository query limits");
        process = new GitProcess(executable, environment, stdoutLimit, stderrLimit);
        timeoutNanos = timeout.toNanos(); writeTimeoutNanos = writeTimeout.toNanos(); network=new GitNetwork(this,process,timeoutNanos,writeTimeoutNanos); this.limits = new dev.tuink.project.git.RepositoryLimits(maximumEntries, GitComparison.MAX_BYTES, RepositoryHistory.MAX_COMMITS);
    }
    /** Queries pin one immutable budget; settings do not change an already running read. */
    public void limits(dev.tuink.project.git.RepositoryLimits limits) { this.limits = java.util.Objects.requireNonNull(limits); }
    @Override public dev.tuink.project.git.RepositoryCapabilities.Result capabilities(String workingFolderUri, BooleanSupplier cancelled) {
        long deadline = System.nanoTime() + Math.min(timeoutNanos, Duration.ofSeconds(5).toNanos());
        try {
            Path folder = workingFolderUri == null ? Path.of(".").toRealPath() : Path.of(URI.create(workingFolderUri)).toRealPath();
            var version = process.run(folder, List.of("--version"), deadline, cancelled);
            String label = text(version.stdout()).strip();
            var match = VERSION.matcher(label);
            boolean supported = version.exitCode() == 0 && match.matches()
                && (Integer.parseInt(match.group(1)) > 2 || Integer.parseInt(match.group(1)) == 2 && Integer.parseInt(match.group(2)) >= 31);
            var extensions = new java.util.ArrayList<String>();
            boolean refsSupported=supported&&(Integer.parseInt(match.group(1))>2||Integer.parseInt(match.group(2))>=36);
            var operations=new java.util.ArrayList<String>(supported?List.of("Status and Files decorations", "Branches, tags and commit graph",
                "File history and comparisons", "Stage/Unstage and saved-file batches", "Commit and repository/global identity",
                "Operation details, Stop and result verification"):List.of());
            if(refsSupported)operations.addAll(List.of("Local branches, tracking/upstream, Switch and local tags", "Worktree list/Open, Create, Move, Lock/Unlock, Remove, Repair and Prune preview"));
            if(supported)operations.addAll(List.of("Remotes, Fetch/Fetch all, Push and server refs", "Pull Fast-forward only / explicit Merge / Rebase, Clone and Init", "Merge operation discovery, conflict stages and shared Source Result", "Explicit Mark resolved and native Continue/Skip/Abort", "Stash list, Index/Working tree/Untracked Diff, Create/Apply/Drop and branch from Stash", "Cherry-pick/Revert, linear and interactive Rebase, explicit autosquash", "Reflog snapshots and Soft/Mixed/Hard Reset", "Explicit Push with a pinned server ref/OID lease", "Exact patch export/import to Working tree, Index or Both", "Linear commit mailboxes with native AM Continue/Skip/Abort", "Literal .gitignore rules through ordinary document Undo/Save", "Manual Bisect with native state and original-branch Reset", "Credential helpers, SSH agent and transient Git/SSH prompts"));
            if(supported)operations.addAll(List.of("Submodules: staged/current OID, Initialize, protected Update and Open", "Repository signing settings, per-Commit/Tag overrides and native verification/trust", "Rebase preserving reviewed merge parent links", "Explicit automatic Bisect with bounded tests and process-group Stop", "Bounded search of changed text with shared commit Diff"));
            var lfs = process.run(folder, List.of("lfs", "version"), deadline, cancelled);
            extensions.add(lfs.exitCode() == 0 ? safe(text(lfs.stdout()).strip()) + " (Status, Track/Untrack and native Fetch/Pull)" : "Git LFS: not detected");
            return new dev.tuink.project.git.RepositoryCapabilities.Ready(new dev.tuink.project.git.RepositoryCapabilities.Snapshot(
                safe(label), supported, extensions, operations,
                List.of("Base repository features require Git 2.31 or newer", "Reflog: 200 entries per request expansion, at most 5000; Reset: at most 5000 paths and 64 MiB per affected working file", "Hard Reset refuses untracked/ignored obstructions and unsupported nested or directory/symlink transitions", "Replay preview: 200 commits, 5000 affected paths, messages up to 64 KiB; preserve-merges is a later mode", "Local branch/tag actions require Git 2.36 or newer (NUL-safe worktree listing)", "Stage: use Mark resolved for conflicts; submodules and symbolic links require explicit file decisions",
                    "Stage/Unstage: whole regular files; post-index-change runs after publication", "Rename/Delete require an unoccupied local branch; rename reflogs are bounded to 4 MiB",
                    "Switch, Rename and tag source leases require files ref storage", "Commit/annotated tags inherit native Git signing; unsupported interactive helpers require system prompt configuration")));
        } catch (GitProcess.Failure failure) { return new dev.tuink.project.git.RepositoryCapabilities.Failure(failure.problem, failure.getMessage()); }
        catch (InterruptedException stopped) { Thread.currentThread().interrupt(); return new dev.tuink.project.git.RepositoryCapabilities.Cancelled(); }
        catch (IOException | IllegalArgumentException | SecurityException failure) {
            return new dev.tuink.project.git.RepositoryCapabilities.Failure(Problem.ACCESS, "Cannot inspect Git capabilities: " + safe(failure.getMessage()));
        }
    }
    @Override public Result status(String workingFolderUri, BooleanSupplier cancelled) {
        return status(workingFolderUri, cancelled, timeoutNanos);
    }
    private Result status(String workingFolderUri, BooleanSupplier cancelled, long timeout) {
        return status(workingFolderUri, cancelled, timeout, null, java.util.Set.of());
    }
    private Result status(String workingFolderUri, BooleanSupplier cancelled, long timeout,
                          Path onlyFile, java.util.Set<String> repositories) {
        var budget = limits;
        long deadline = System.nanoTime() + timeout;
        try {
            Path folder = Path.of(URI.create(workingFolderUri)).toRealPath();
            if (!Files.isDirectory(folder)) return new Failure(Problem.ACCESS, "Working folder is unavailable");
            var version = process.run(folder, List.of("--version"), deadline, cancelled);
            var match = VERSION.matcher(text(version.stdout()).strip());
            if (version.exitCode() != 0 || !match.matches() || Integer.parseInt(match.group(1)) < 2
                || Integer.parseInt(match.group(1)) == 2 && Integer.parseInt(match.group(2)) < 31)
                return new Failure(Problem.UNSUPPORTED_GIT, "Repository browsing requires Git 2.31 or newer");
            var top = process.run(folder, List.of("rev-parse", "--path-format=absolute", "--show-toplevel"), deadline, cancelled);
            if (top.exitCode() != 0) {
                String error = text(top.stderr());
                if (error.contains("not a git repository")) return new NotRepository();
                return failed(error);
            }
            Path workTree = path(top.stdout());
            Path gitDirectory = path(query(folder, List.of("rev-parse", "--absolute-git-dir"), deadline, cancelled));
            Path common = path(query(folder, List.of("rev-parse", "--path-format=absolute", "--git-common-dir"), deadline, cancelled));
            var location = new Location(workTree.toUri().toString(), gitDirectory.toUri().toString(), common.toUri().toString());
            var arguments = new java.util.ArrayList<>(List.of("--git-dir=" + gitDirectory, "--work-tree=" + workTree,
                "--literal-pathspecs", "status", "--porcelain=v2", "-z", "--branch", "--untracked-files=all", "--ignore-submodules=none"));
            if (onlyFile != null) {
                if (!repositories.contains(location.commonDirectory()) || !onlyFile.startsWith(workTree)
                        || onlyFile.equals(workTree)) return new NotRepository();
                String relative = workTree.relativize(onlyFile).toString();
                if (!workTree.resolve(relative).equals(onlyFile))
                    return new Failure(Problem.INVALID_RESPONSE, "This platform cannot stage this Git path");
                arguments.add("--");
                arguments.add(relative);
            }
            byte[] status = query(workTree, arguments, deadline, cancelled);
            // External changes to a .git indirection must not mix identities from different discoveries.
            if (!workTree.equals(path(query(folder, List.of("rev-parse", "--path-format=absolute", "--show-toplevel"), deadline, cancelled)))
                || !gitDirectory.equals(path(query(folder, List.of("rev-parse", "--absolute-git-dir"), deadline, cancelled)))
                || !common.equals(path(query(folder, List.of("rev-parse", "--path-format=absolute", "--git-common-dir"), deadline, cancelled)))
                || !folder.equals(Path.of(URI.create(workingFolderUri)).toRealPath()))
                return new Failure(Problem.CONTEXT_CHANGED, "Repository changed during refresh; refresh again");
            var parsed = PorcelainStatus.parse(location, status, budget.entries());
            return new Ready(new dev.tuink.project.git.RepositorySnapshot(location, parsed.head(), parsed.entries(), parsed.truncated(), folder.toUri().toString()));
        } catch (GitProcess.Failure failure) { return new Failure(failure.problem, failure.getMessage()); }
        catch (InterruptedException cancelledQuery) { Thread.currentThread().interrupt(); return new Cancelled(); }
        catch (IllegalArgumentException invalid) { return new Failure(Problem.INVALID_RESPONSE, "Git returned an unsupported repository response"); }
        catch (IOException | SecurityException inaccessible) { return new Failure(Problem.ACCESS, "Cannot read the repository: " + safe(inaccessible.getMessage())); }
    }
    private byte[] query(Path folder, List<String> arguments, long deadline, BooleanSupplier cancelled) throws IOException, InterruptedException {
        var output = process.run(folder, arguments, deadline, cancelled);
        if (output.exitCode() != 0) throw new GitProcess.Failure(Problem.COMMAND_FAILED, "Git: " + safe(text(output.stderr())));
        return output.stdout();
    }
    @Override public RepositoryComparison.Result compare(RepositoryComparison.Request request, BooleanSupplier cancelled) {
        try { return new RepositoryComparison.Ready(new GitComparison(process, timeoutNanos, request, cancelled, limits.diffBytes()).read()); }
        catch (GitProcess.Failure failed) { return new RepositoryComparison.Failure(failed.problem, failed.getMessage()); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return new RepositoryComparison.Cancelled(); }
        catch (IOException | IllegalArgumentException | SecurityException failed) {
            return new RepositoryComparison.Failure(Problem.ACCESS, "Cannot read Git comparison: " + safe(failed.getMessage()));
        }
    }
    @Override public dev.tuink.project.git.RepositoryDeletedFile.Result deletedFile(RepositoryComparison.Request request, BooleanSupplier cancelled) {
        try { return new dev.tuink.project.git.RepositoryDeletedFile.Ready(new GitComparison(process, timeoutNanos, request, cancelled, limits.diffBytes()).deletedFile()); }
        catch (GitProcess.Failure failure) { return new dev.tuink.project.git.RepositoryDeletedFile.Failure(failure.problem, failure.getMessage()); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return new dev.tuink.project.git.RepositoryDeletedFile.Cancelled(); }
        catch (IOException | IllegalArgumentException | SecurityException failure) {
            return new dev.tuink.project.git.RepositoryDeletedFile.Failure(Problem.ACCESS, "Cannot open deleted file: " + safe(failure.getMessage()));
        }
    }
    @Override public dev.tuink.project.git.RepositoryDeletedFile.Result restoreDeletedFile(dev.tuink.project.git.RepositoryDeletedFile.Content content, BooleanSupplier cancelled) {
        try { return new GitComparison(process, timeoutNanos, content.request(), cancelled, limits.diffBytes()).restoreDeletedFile(content); }
        catch (GitProcess.Failure failure) { return new dev.tuink.project.git.RepositoryDeletedFile.Failure(failure.problem, failure.getMessage()); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return new dev.tuink.project.git.RepositoryDeletedFile.Cancelled(); }
        catch (IOException | IllegalArgumentException | SecurityException failure) {
            return new dev.tuink.project.git.RepositoryDeletedFile.Failure(Problem.ACCESS, "Cannot restore deleted file: " + safe(failure.getMessage()));
        }
    }
    @Override public boolean comparisonCurrent(RepositoryComparison.Snapshot snapshot, BooleanSupplier cancelled) {
        try { return new GitComparison(process, timeoutNanos, snapshot.request(), cancelled, limits.diffBytes()).current(snapshot.version()); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return false; }
        catch (IOException | IllegalArgumentException | SecurityException failed) { return false; }
    }
    @Override public dev.tuink.project.git.RepositoryStage.Preparation prepareStage(RepositoryComparison.Request request,
            dev.tuink.project.git.RepositoryStage.Action action, BooleanSupplier cancelled) {
        try {
            var comparison = new GitComparison(process, timeoutNanos, request, cancelled, RepositoryStage.MAX_SAVED_BYTES);
            var version = comparison.capture(action);
            if (!comparison.current(version)) throw GitReadContext.changed("Saved inputs changed while preparing the index operation");
            String mode = action == RepositoryStage.Action.STAGE && version.diskSize() >= 0
                ? stageMode(request, version, cancelled) : "";
            var prepared = new dev.tuink.project.git.RepositoryStage.Request(request, version, action, mode);
            if (!prepared.applicable()) throw GitReadContext.invalid("Select a resolved ordinary file for this index operation");
            GitStage.preflight(new GitReadContext(process, timeoutNanos, request.location(), cancelled), prepared);
            return new dev.tuink.project.git.RepositoryStage.Prepared(prepared);
        } catch (GitProcess.Failure failure) { return new dev.tuink.project.git.RepositoryStage.Failure(failure.problem, failure.getMessage()); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return new dev.tuink.project.git.RepositoryStage.Failure(Problem.COMMAND_FAILED, "Index preparation cancelled"); }
        catch (IOException | IllegalArgumentException | SecurityException failure) {
            return new dev.tuink.project.git.RepositoryStage.Failure(Problem.ACCESS, "Cannot prepare the saved file: " + safe(failure.getMessage()));
        }
    }
    private String stageMode(RepositoryComparison.Request request, RepositoryComparison.Version version, BooleanSupplier cancelled)
            throws IOException, InterruptedException {
        var read = new GitReadContext(process, timeoutNanos, request.location(), cancelled);
        Path file = Path.of(URI.create(request.location().workTree())).resolve(request.entry().path().utf8().orElseThrow());
        return GitStage.mode(read, file, version.index());
    }

    @Override public RepositoryStage.AutoStageResult stageAfterSave(java.util.Set<String> repositories, String fileUri,
            String savedDigest, long savedSize, byte[] previousBytes, boolean previousExecutable, BooleanSupplier cancelled) {
        try {
            Path file = Path.of(URI.create(fileUri));
            var status = status(file.getParent().toUri().toString(), cancelled, timeoutNanos, file, repositories);
            if (status instanceof Failure failure) return new RepositoryStage.AutoStageFailed(failure.message());
            if (!(status instanceof Ready ready)) return new RepositoryStage.AutoStageSkipped();
            var snapshot = ready.snapshot();
            var repository = snapshot.location();
            String relative = Path.of(URI.create(repository.workTree())).relativize(file).toString();
            var path = new GitPath(relative.getBytes(StandardCharsets.UTF_8));
            var entry = snapshot.entries().stream().filter(e -> e.path().equals(path)).findFirst().orElse(null);
            if (entry == null || !entry.unstaged() || entry.workTree() == RepositorySnapshot.Change.ADDED
                    || entry.conflict() || entry.submodule().present())
                return new RepositoryStage.AutoStageSkipped();
            var request = new RepositoryComparison.Request(repository, snapshot.head(), entry, RepositoryComparison.Kind.UNSTAGED);
            var comparison = new GitComparison(process, timeoutNanos, request, cancelled, RepositoryStage.MAX_SAVED_BYTES);
            var version = comparison.capture(RepositoryStage.Action.STAGE);
            if (version.diskSize() != savedSize || !version.diskDigest().equals(savedDigest))
                return new RepositoryStage.AutoStageFailed("Saved file changed before staging");
            if (!comparison.autoStageAllowed(version, previousBytes, previousExecutable))
                return new RepositoryStage.AutoStageSkipped();
            String mode = stageMode(request, version, cancelled);
            // The existing index transaction rechecks the pinned version under index.lock before publishing.
            var result = stage(new RepositoryStage.Request(request, version, RepositoryStage.Action.STAGE, mode), cancelled);
            return result instanceof RepositoryStage.Failure failure ? new RepositoryStage.AutoStageFailed(failure.message())
                : new RepositoryStage.AutoStaged();
        } catch (GitProcess.Failure failure) {
            return new RepositoryStage.AutoStageFailed(failure.getMessage());
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return new RepositoryStage.AutoStageFailed("Git auto-stage interrupted");
        } catch (IOException | IllegalArgumentException | SecurityException failure) {
            return new RepositoryStage.AutoStageFailed("Cannot stage the saved file: " + safe(failure.getMessage()));
        }
    }
    @Override public dev.tuink.project.git.RepositoryRestore.Preparation prepareRestore(RepositoryComparison.Request request,
            dev.tuink.project.git.RepositoryRestore.Source source, String oid, String mode, BooleanSupplier cancelled) {
        try {
            return new dev.tuink.project.git.RepositoryRestore.Ready(new GitComparison(process, timeoutNanos, request, cancelled, 32 * 1024 * 1024)
                .prepareRestore(source, oid, mode));
        } catch (GitProcess.Failure failure) { return new dev.tuink.project.git.RepositoryRestore.Failure(failure.problem, failure.getMessage()); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return new dev.tuink.project.git.RepositoryRestore.Failure(Problem.COMMAND_FAILED, "Restore preparation cancelled"); }
        catch (IOException | IllegalArgumentException | SecurityException failure) { return new dev.tuink.project.git.RepositoryRestore.Failure(Problem.ACCESS, "Cannot prepare working file restoration"); }
    }
    @Override public dev.tuink.project.git.RepositoryRestore.ContentResult restoreContent(dev.tuink.project.git.RepositoryRestore.Request request, BooleanSupplier cancelled) {
        try { return new dev.tuink.project.git.RepositoryRestore.Content(new GitComparison(process,timeoutNanos,request.comparison(),cancelled,limits.diffBytes()).restoreContent(request)); }
        catch (GitProcess.Failure failure) { return new dev.tuink.project.git.RepositoryRestore.Failure(failure.problem,failure.getMessage()); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt();return new dev.tuink.project.git.RepositoryRestore.Failure(Problem.COMMAND_FAILED,"Version reading cancelled"); }
        catch (IOException | RuntimeException failure) { return new dev.tuink.project.git.RepositoryRestore.Failure(Problem.ACCESS,"Cannot read the selected Git version"); }
    }
    @Override public dev.tuink.project.git.RepositoryPatch.Validation validatePatch(dev.tuink.project.git.RepositoryPatch.Request request,BooleanSupplier cancelled) {
        try { GitPatch.prepare(process,timeoutNanos,request,cancelled);return new dev.tuink.project.git.RepositoryPatch.Validation(true,""); }
        catch(InterruptedException interrupted) {Thread.currentThread().interrupt();return new dev.tuink.project.git.RepositoryPatch.Validation(false,"Patch validation cancelled");}
        catch(IOException | RuntimeException failure) {return new dev.tuink.project.git.RepositoryPatch.Validation(false,failure.getMessage()==null?"Cannot validate the patch":failure.getMessage());}
    }
    @Override public dev.tuink.project.git.RepositoryStage.Preparation prepareBatch(String folder,
            dev.tuink.project.git.RepositoryStage.Action action, BooleanSupplier cancelled) {
        var status = status(folder, cancelled);
        if (!(status instanceof Ready ready)) return new dev.tuink.project.git.RepositoryStage.Failure(Problem.ACCESS,
            status instanceof Failure failure ? failure.message() : "No repository is available");
        var snapshot = ready.snapshot();
        if (snapshot.truncated()) return new dev.tuink.project.git.RepositoryStage.Failure(Problem.OUTPUT_LIMIT, "Status is incomplete; increase the Git list limit before preparing all files");
        var files = new java.util.ArrayList<dev.tuink.project.git.RepositoryStage.Request>();
        long deadline = System.nanoTime() + writeTimeoutNanos;
        for (var entry : snapshot.entries()) {
            if (cancelled.getAsBoolean() || System.nanoTime() >= deadline) return new dev.tuink.project.git.RepositoryStage.Failure(Problem.TIMEOUT, "Batch preparation cancelled or timed out");
            boolean selected = action == dev.tuink.project.git.RepositoryStage.Action.UNSTAGE ? entry.staged() : entry.unstaged() || entry.untracked();
            if (!selected) continue;
            if (entry.conflict() || entry.submodule().present()) return new dev.tuink.project.git.RepositoryStage.Failure(Problem.INVALID_RESPONSE,
                "Batch not started · " + entry.path().label() + ": " + (entry.conflict() ? "resolve conflicts first" : "submodule index operations require Git in a terminal"));
            var prepared = prepareStage(new RepositoryComparison.Request(snapshot.location(), snapshot.head(), entry,
                action == dev.tuink.project.git.RepositoryStage.Action.UNSTAGE ? RepositoryComparison.Kind.STAGED : RepositoryComparison.Kind.UNSTAGED), action, cancelled);
            if (prepared instanceof dev.tuink.project.git.RepositoryStage.Prepared value) files.add(value.request());
            else if (prepared instanceof dev.tuink.project.git.RepositoryStage.Failure failure)
                return new dev.tuink.project.git.RepositoryStage.Failure(failure.problem(), "Batch not started · " + entry.path().label() + ": " + failure.message());
            else return prepared;
        }
        if (files.isEmpty()) return new dev.tuink.project.git.RepositoryStage.Failure(Problem.COMMAND_FAILED, "No applicable saved changes");
        return localRead(() -> {
            GitStage.checkParents(new GitReadContext(process, deadline - System.nanoTime(), snapshot.location(), cancelled), files);
            return new RepositoryStage.BatchPrepared(new RepositoryStage.Batch(files, action));
        }, (problem, message) -> new RepositoryStage.Failure(problem, "Batch not started · " + message));
    }
    @Override public dev.tuink.project.git.RepositoryCommit.Result prepareCommit(String folder, BooleanSupplier cancelled) {
        var status = status(folder, cancelled);
        if (!(status instanceof Ready ready)) return new dev.tuink.project.git.RepositoryCommit.Failure(Problem.ACCESS,
            status instanceof Failure failure ? failure.message() : "Open a Git repository before Commit");
        var snapshot = ready.snapshot();
        try {
            var read = new GitReadContext(process, timeoutNanos, snapshot.location(), cancelled); read.verify(snapshot.head());
            String manifest = GitCommit.manifest(read);
            var identity = new GitIdentity(process, snapshot, timeoutNanos, cancelled).read(dev.tuink.project.git.RepositoryIdentity.Scope.REPOSITORY);
            String author = identity.effectiveName() + " <" + identity.effectiveEmail() + ">";
            String problem = snapshot.truncated() ? "Status is incomplete; increase the list limit"
                : snapshot.entries().stream().anyMatch(dev.tuink.project.git.RepositorySnapshot.Entry::conflict) ? "Resolve conflicts before Commit"
                : !dev.tuink.project.git.RepositoryIdentity.validName(identity.effectiveName()) || !dev.tuink.project.git.RepositoryIdentity.validEmail(identity.effectiveEmail())
                    ? "Set your name and email in Settings → Git → Identity" : "";
            var operation=GitMerge.metadata(read);
            var mergeHeads=operation.getOrDefault("MERGE_HEAD","").lines().filter(v->v.matches("[0-9a-f]{40}|[0-9a-f]{64}")).toList();
            for(String name:List.of("CHERRY_PICK_HEAD","REVERT_HEAD","rebase-merge","rebase-apply","sequencer"))
                if(operation.containsKey(name))problem="Finish the current Git operation before an ordinary Commit";
            if(operation.containsKey("MERGE_HEAD")&&mergeHeads.isEmpty())problem="Invalid MERGE_HEAD; inspect the operation";
            String operationVersion=GitMerge.metadataVersion(read);
            String initialMessage="";
            if(!mergeHeads.isEmpty()){
                var cleaned=process.readInput(Path.of(URI.create(snapshot.location().workTree())),List.of("stripspace","--strip-comments"),operation.getOrDefault("MERGE_MSG","").getBytes(StandardCharsets.UTF_8),System.nanoTime()+timeoutNanos,cancelled);
                if(cleaned.exitCode()!=0)throw GitReadContext.invalid("Cannot prepare the recorded Merge message");initialMessage=GitReadContext.utf8(cleaned.stdout());
            }

            read.verify(snapshot.head());
            if (!manifest.equals(GitCommit.manifest(read))) throw GitReadContext.changed("Index changed while reading Commit");
            String version;
            try { version = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                .digest((snapshot.head().name() + "\0" + snapshot.head().objectId() + "\0" + manifest + "\0" + author+"\0"+operationVersion).getBytes(StandardCharsets.UTF_8))); }
            catch (java.security.NoSuchAlgorithmException missing) { throw new AssertionError(missing); }
            return new dev.tuink.project.git.RepositoryCommit.Ready(new dev.tuink.project.git.RepositoryCommit.Preview(snapshot, manifest, version, author, problem,mergeHeads,operationVersion,initialMessage));
        } catch (GitProcess.Failure failure) { return new dev.tuink.project.git.RepositoryCommit.Failure(failure.problem, failure.getMessage()); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return new dev.tuink.project.git.RepositoryCommit.Cancelled(); }
        catch (IOException | IllegalArgumentException | SecurityException failure) { return new dev.tuink.project.git.RepositoryCommit.Failure(Problem.ACCESS, "Cannot prepare Commit: " + safe(failure.getMessage())); }
    }
    @Override public dev.tuink.project.git.RepositoryIdentity.Result identity(String folder, dev.tuink.project.git.RepositoryIdentity.Scope scope, BooleanSupplier cancelled) {
        var status = status(folder, cancelled);
        if (!(status instanceof Ready ready)) return new dev.tuink.project.git.RepositoryIdentity.Failure(Problem.ACCESS,
            status instanceof Failure failure ? failure.message() : "Open a repository to configure Git identity");
        try { return new dev.tuink.project.git.RepositoryIdentity.Ready(new GitIdentity(process, ready.snapshot(), timeoutNanos, cancelled).read(scope)); }
        catch (GitProcess.Failure failure) { return new dev.tuink.project.git.RepositoryIdentity.Failure(failure.problem, failure.getMessage()); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return new dev.tuink.project.git.RepositoryIdentity.Cancelled(); }
        catch (IOException | IllegalArgumentException | SecurityException failure) { return new dev.tuink.project.git.RepositoryIdentity.Failure(Problem.ACCESS, "Cannot read Git identity: " + safe(failure.getMessage())); }
    }
    @Override public dev.tuink.project.git.RepositoryRefs.Result refPreview(dev.tuink.project.git.RepositoryRefs.Target target, BooleanSupplier cancelled) {
        try { return new dev.tuink.project.git.RepositoryRefs.Ready(new GitRefs(process,target,timeoutNanos,cancelled).preview()); }
        catch (GitProcess.Failure failed) { return new dev.tuink.project.git.RepositoryRefs.Failure(failed.problem,failed.getMessage()); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return new dev.tuink.project.git.RepositoryRefs.Cancelled(); }
        catch (IOException | RuntimeException failed) { return new dev.tuink.project.git.RepositoryRefs.Failure(Problem.ACCESS,"Cannot read ref: "+safe(failed.getMessage())); }
    }
    @Override public dev.tuink.project.git.RepositoryWrite.Result write(dev.tuink.project.git.RepositoryWrite.Request request,
            dev.tuink.project.git.RepositoryOperation.Monitor monitor, BooleanSupplier stopped) {
        return GitNativeCheckout.result(request,()->writeRequest(request,monitor,stopped));
    }
    private RepositoryWrite.Result writeRequest(RepositoryWrite.Request request,RepositoryOperation.Monitor monitor,BooleanSupplier stopped) {
        if(request instanceof RepositorySubmodules.Plan plan)return new GitSubmodules(this,process,timeoutNanos,writeTimeoutNanos,authentication).write(plan,monitor,stopped);
        if(request instanceof RepositoryLfs.Plan plan)return new GitLfs(this,process,timeoutNanos,writeTimeoutNanos,authentication).write(plan,monitor,stopped);
        if(request instanceof RepositorySigning.Plan plan)return new GitSigning(this,process,timeoutNanos,writeTimeoutNanos).write(plan,monitor,stopped);
        if(request instanceof RepositoryBisectRun.Plan plan)return new GitBisectRun(this,process,timeoutNanos,writeTimeoutNanos).write(plan,monitor,stopped);
        if(request instanceof dev.tuink.project.git.RepositoryPatchTransfer.Plan plan)return new GitPatchTransfer(this,process,timeoutNanos,writeTimeoutNanos).write(plan,monitor,stopped);
        if(request instanceof dev.tuink.project.git.RepositoryBisect.Plan plan)return new GitBisect(this,process,timeoutNanos,writeTimeoutNanos).write(plan,monitor,stopped);
        if(request instanceof dev.tuink.project.git.RepositoryWorktrees.Plan plan)return new GitWorktrees(this,process,timeoutNanos,writeTimeoutNanos).write(plan,monitor,stopped);
        if(request instanceof dev.tuink.project.git.RepositoryRecovery.Plan plan)return new GitRecovery(this,process,timeoutNanos,writeTimeoutNanos).write(plan,monitor,stopped);
        if(request instanceof dev.tuink.project.git.RepositoryRewrite.Plan plan)return new GitRewrite(this,process,timeoutNanos,writeTimeoutNanos).write(plan,monitor,stopped);
        if(request instanceof dev.tuink.project.git.RepositoryStash.Plan plan)return new GitStash(this,process,timeoutNanos,writeTimeoutNanos).write(plan,monitor,stopped);
        if(request instanceof dev.tuink.project.git.RepositoryMerge.Plan plan)return new GitMerge(this,process,timeoutNanos,writeTimeoutNanos).write(plan,monitor,stopped);
        if(networkRequest(request))return network.write(request,authentication,monitor,stopped);
        return new GitMutations(this, process, writeTimeoutNanos, timeoutNanos).write(request, monitor, stopped);
    }
    @Override public dev.tuink.project.git.RepositoryWrite.Result checkWrite(dev.tuink.project.git.RepositoryWrite.Request request, String token) {
        try {GitNativeCheckout.requireSettled(Path.of(URI.create(request.location().gitDirectory())));}
        catch(IOException pending){return RepositoryWrite.Result.unknown(pending.getMessage());}
        if(request instanceof RepositorySubmodules.Plan plan)return new GitSubmodules(this,process,timeoutNanos,writeTimeoutNanos,authentication).check(plan,token);
        if(request instanceof RepositoryLfs.Plan plan)return new GitLfs(this,process,timeoutNanos,writeTimeoutNanos,authentication).check(plan,token);
        if(request instanceof RepositorySigning.Plan plan)return new GitSigning(this,process,timeoutNanos,writeTimeoutNanos).check(plan,token);
        if(request instanceof RepositoryBisectRun.Plan plan)return new GitBisectRun(this,process,timeoutNanos,writeTimeoutNanos).check(plan,token);
        if(request instanceof dev.tuink.project.git.RepositoryPatchTransfer.Plan plan)return new GitPatchTransfer(this,process,timeoutNanos,writeTimeoutNanos).check(plan,token);
        if(request instanceof dev.tuink.project.git.RepositoryBisect.Plan plan)return new GitBisect(this,process,timeoutNanos,writeTimeoutNanos).check(plan,token);
        if(request instanceof dev.tuink.project.git.RepositoryWorktrees.Plan plan)return new GitWorktrees(this,process,timeoutNanos,writeTimeoutNanos).check(plan,token);
        if(request instanceof dev.tuink.project.git.RepositoryRecovery.Plan plan)return new GitRecovery(this,process,timeoutNanos,writeTimeoutNanos).check(plan,token);
        if(request instanceof dev.tuink.project.git.RepositoryRewrite.Plan plan)return new GitRewrite(this,process,timeoutNanos,writeTimeoutNanos).check(plan,token);
        if(request instanceof dev.tuink.project.git.RepositoryStash.Plan plan)return new GitStash(this,process,timeoutNanos,writeTimeoutNanos).check(plan,token);
        if(request instanceof dev.tuink.project.git.RepositoryMerge.Plan plan)return new GitMerge(this,process,timeoutNanos,writeTimeoutNanos).check(plan,token);
        if(networkRequest(request))return network.check(request,token,authentication);
        return new GitMutations(this, process, writeTimeoutNanos, timeoutNanos).check(request, token);
    }
    @Override public dev.tuink.project.git.RepositoryStage.Result stage(dev.tuink.project.git.RepositoryStage.Request request, BooleanSupplier cancelled) {
        return stageOperation(request, dev.tuink.project.git.RepositoryOperation.Monitor.NONE, cancelled).result();
    }
    @Override public dev.tuink.project.git.RepositoryStage.Execution stageOperation(dev.tuink.project.git.RepositoryStage.Request request,
            dev.tuink.project.git.RepositoryOperation.Monitor monitor, BooleanSupplier stopped) {
        long verification = Math.min(timeoutNanos, Duration.ofSeconds(5).toNanos());
        return new GitStage(process, request, writeTimeoutNanos, stopped, monitor).run(
            () -> status(request.comparison().location().workTree(), () -> false, verification), verification);
    }
    @Override public dev.tuink.project.git.RepositoryStage.State stageState(dev.tuink.project.git.RepositoryStage.Request request, String desiredIndexEntry) {
        long verification = Math.min(timeoutNanos, Duration.ofSeconds(5).toNanos());
        boolean interrupted = Thread.interrupted();
        try {
            return GitStageState.read(process, verification, request, desiredIndexEntry,
                () -> status(request.comparison().location().workTree(), () -> false, verification));
        } finally { if (interrupted) Thread.currentThread().interrupt(); }
    }
    @Override public RepositoryBranches.CatalogResult branches(RepositoryBranches.Request request, BooleanSupplier cancelled) {
        return branchRead(request.location(), cancelled, reader -> new RepositoryBranches.CatalogReady(reader.catalog(request)), failure -> failure, RepositoryBranches.Cancelled::new);
    }
    @Override public RepositoryBranches.ComparisonResult compareBranches(RepositoryBranches.ComparisonRequest request, BooleanSupplier cancelled) {
        return branchRead(request.context().location(), cancelled, reader -> new RepositoryBranches.ComparisonReady(reader.compare(request)), failure -> failure, RepositoryBranches.Cancelled::new);
    }
    @Override public RepositoryBranches.FileResult compareBranchFile(RepositoryBranches.FileRequest request, BooleanSupplier cancelled) {
        return branchRead(request.comparison().request().context().location(), cancelled, reader -> new RepositoryBranches.FileReady(reader.file(request)), failure -> failure, RepositoryBranches.Cancelled::new);
    }
    @FunctionalInterface private interface BranchRead<R> { R read(GitBranchesReader reader) throws IOException, InterruptedException; }
    @Override public RepositoryHistory.PageResult history(RepositoryHistory.PageRequest request, BooleanSupplier cancelled) {
        return historyRead(request.target(), cancelled, reader -> new RepositoryHistory.PageReady(reader.page(request)), failure -> failure, RepositoryHistory.Cancelled::new);
    }
    @Override public RepositoryHistory.FilesResult commitFiles(RepositoryHistory.CommitRequest request, BooleanSupplier cancelled) {
        return historyRead(request.target(), cancelled, reader -> new RepositoryHistory.FilesReady(reader.files(request)), failure -> failure, RepositoryHistory.Cancelled::new);
    }
    @Override public RepositoryHistory.DiffResult commitDiff(RepositoryHistory.FileRequest request, BooleanSupplier cancelled) {
        return historyRead(request.files().request().target(), cancelled, reader -> new RepositoryHistory.DiffReady(reader.diff(request)), failure -> failure, RepositoryHistory.Cancelled::new);
    }
    @Override public RepositoryHistory.VersionResult historicalFile(RepositoryHistory.VersionRequest request, BooleanSupplier cancelled) {
        return historyRead(request.file().files().request().target(), cancelled, reader -> new RepositoryHistory.VersionReady(reader.version(request)), failure -> failure, RepositoryHistory.Cancelled::new);
    }
    @FunctionalInterface private interface HistoryRead<R> { R read(GitHistoryReader reader) throws IOException, InterruptedException; }
    @Override public RepositoryFileHistory.PageResult fileHistory(RepositoryFileHistory.PageRequest request, BooleanSupplier cancelled) {
        return fileHistoryRead(request.target(), cancelled, reader -> new RepositoryFileHistory.PageReady(reader.page(request)), failure -> failure, RepositoryFileHistory.Cancelled::new);
    }
    @Override public RepositoryFileHistory.DiffResult fileHistoryDiff(RepositoryFileHistory.CompareRequest request, BooleanSupplier cancelled) {
        return fileHistoryRead(request.selected().target(), cancelled, reader -> new RepositoryFileHistory.DiffReady(reader.diff(request)), failure -> failure, RepositoryFileHistory.Cancelled::new);
    }
    @Override public RepositoryFileHistory.ContentResult fileHistoryContent(RepositoryFileHistory.ContentRequest request, BooleanSupplier cancelled) {
        return fileHistoryRead(request.selected().target(), cancelled, reader -> new RepositoryFileHistory.ContentReady(reader.content(request)), failure -> failure, RepositoryFileHistory.Cancelled::new);
    }
    @Override public boolean fileHistoryCurrent(RepositoryFileHistory.EntryRequest request, BooleanSupplier cancelled) {
        return fileHistoryRead(request.target(), cancelled, reader -> reader.current(request), failure -> false, () -> false);
    }
    @FunctionalInterface private interface FileHistoryRead<R> { R read(GitFileHistoryReader reader) throws IOException, InterruptedException; }
    private <R> R fileHistoryRead(RepositoryFileHistory.Target target, BooleanSupplier cancelled, FileHistoryRead<R> work,
        java.util.function.Function<RepositoryFileHistory.Failure, R> failure, java.util.function.Supplier<R> cancellation) {
        var budget = limits;
        try { return work.read(new GitFileHistoryReader(new GitReadContext(process, timeoutNanos, target.context().location(), cancelled, budget), fileHistoryCache)); }
        catch (GitProcess.Failure failed) { return failure.apply(new RepositoryFileHistory.Failure(failed.problem, failed.getMessage())); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return cancellation.get(); }
        catch (IllegalArgumentException malformed) { return failure.apply(new RepositoryFileHistory.Failure(Problem.INVALID_RESPONSE, "Unsupported file history response")); }
        catch (IOException | SecurityException inaccessible) { return failure.apply(new RepositoryFileHistory.Failure(Problem.ACCESS, "Cannot read file history: " + safe(inaccessible.getMessage()))); }
    }
    private <R> R historyRead(RepositoryHistory.Target target, BooleanSupplier cancelled, HistoryRead<R> work,
        java.util.function.Function<RepositoryHistory.Failure, R> failure, java.util.function.Supplier<R> cancellation) {
        var budget = limits;
        try { return work.read(new GitHistoryReader(new GitReadContext(process, timeoutNanos, target.context().location(), cancelled, budget), budget.entries())); }
        catch (GitProcess.Failure failed) { return failure.apply(new RepositoryHistory.Failure(failed.problem, failed.getMessage())); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return cancellation.get(); }
        catch (IllegalArgumentException malformed) { return failure.apply(new RepositoryHistory.Failure(Problem.INVALID_RESPONSE, "Unsupported Git history response")); }
        catch (IOException | SecurityException inaccessible) { return failure.apply(new RepositoryHistory.Failure(Problem.ACCESS, "Cannot read history: " + safe(inaccessible.getMessage()))); }
    }
    private <R> R branchRead(Location location, BooleanSupplier cancelled, BranchRead<R> work,
        java.util.function.Function<RepositoryBranches.Failure, R> failure, java.util.function.Supplier<R> cancellation) {
        var budget = limits;
        try { return work.read(new GitBranchesReader(new GitReadContext(process, timeoutNanos, location, cancelled, budget), budget.entries())); }
        catch (GitProcess.Failure failed) { return failure.apply(new RepositoryBranches.Failure(failed.problem, failed.getMessage())); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return cancellation.get(); }
        catch (IllegalArgumentException malformed) { return failure.apply(new RepositoryBranches.Failure(Problem.INVALID_RESPONSE, "Unsupported Git branch response")); }
        catch (IOException | SecurityException inaccessible) { return failure.apply(new RepositoryBranches.Failure(Problem.ACCESS, "Cannot read branches: " + safe(inaccessible.getMessage()))); }
    }
    private static Path path(byte[] bytes) throws IOException {
        if (bytes.length < 2 || bytes[bytes.length - 1] != '\n') throw new IllegalArgumentException("Missing Git path terminator");
        // Remove exactly Git's terminator: newline and whitespace can be part of the actual directory name.
        String decoded = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes, 0, bytes.length - 1)).toString();
        Path path = Path.of(decoded);
        if (!path.isAbsolute()) throw new IllegalArgumentException("Git did not return an absolute path");
        return path.toRealPath();
    }
    private static String text(byte[] bytes) { return new String(bytes, StandardCharsets.UTF_8); }
    private static String safe(String message) {
        if (message == null) return "unavailable";
        int end = Math.min(message.length(), 1024);
        if (end < message.length() && Character.isHighSurrogate(message.charAt(end - 1)) && Character.isLowSurrogate(message.charAt(end))) end--;
        String bounded = message.substring(0, end);
        return GitPath.display(bounded).strip();
    }
    private static Failure failed(String message) { return new Failure(Problem.COMMAND_FAILED, "Git: " + safe(message)); }
}
