package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.function.BooleanSupplier;

/** One write gate, diagnostic protocol and reconciliation path for index, commit and identity. */
final class GitMutations {
    private final GitCliRepositoryService service;
    private final GitProcess process;
    private final long timeout, verification;
    GitMutations(GitCliRepositoryService service, GitProcess process, long timeout, long readTimeout) {
        this.service = service; this.process = process; this.timeout = timeout;
        verification = Math.min(readTimeout, Duration.ofSeconds(5).toNanos());
    }
    RepositoryWrite.Result write(RepositoryWrite.Request request, RepositoryOperation.Monitor monitor, BooleanSupplier stopped) {
        monitor.phase(RepositoryOperation.Phase.QUEUED); long deadline = System.nanoTime() + timeout;
        try {
            return GitWriteCoordinator.run(Path.of(URI.create(request.location().commonDirectory())), deadline, stopped, () -> {
                if (request instanceof RepositoryStage.Request stage) return stage(service.stageOperation(stage, monitor, stopped));
                if (request instanceof RepositoryStage.Batch batch) return batch(batch, monitor, stopped, deadline);
                if (request instanceof RepositoryPatch.Request patch && patch.action() != RepositoryPatch.Action.RESTORE) {
                    var content = GitPatch.prepare(process, deadline - System.nanoTime(), patch, stopped);
                    return stage(new GitStage(process, patch.indexRequest(), deadline - System.nanoTime(), stopped, monitor).content(content)
                        .run(() -> service.status(patch.location().workTree(), () -> false), verification));
                }
                return other(request, monitor, stopped, deadline);
            });
        } catch (IOException | InterruptedException | RuntimeException failure) {
            boolean interrupted = Thread.interrupted();
            try {
                var result = check(request, "");
                return result(result, description(failure), stopped.getAsBoolean() || interrupted, false);
            } finally { if (interrupted) Thread.currentThread().interrupt(); monitor.phase(RepositoryOperation.Phase.FINISHED); }
        }
    }
    private RepositoryWrite.Result other(RepositoryWrite.Request request, RepositoryOperation.Monitor monitor, BooleanSupplier stopped, long deadline) {
        String report = ""; boolean success = false, interrupted = false; String token = "";
        try {
            monitor.phase(RepositoryOperation.Phase.PREPARING);
            if (request instanceof RepositoryCommit.Request commit) {
                var current = service.prepareCommit(request.location().workTree(), stopped);
                if (!(current instanceof RepositoryCommit.Ready ready) || !ready.preview().version().equals(commit.preview().version()))
                    throw GitReadContext.changed("Commit inputs changed; refresh and review the staged files");
                var receipt = new GitCommit(process, commit, deadline - System.nanoTime(), stopped, monitor).run();
                var output = receipt.output(); token = receipt.objectId();
                success = output.exitCode() == 0 && !token.isEmpty();
                report = success ? "Commit created @" + token.substring(0, Math.min(12, token.length())) : "Git commit failed: " + safe(output.stderr());
            } else if (request instanceof RepositoryIdentity.Change identity) {
                var snapshot = ready(request.location());
                new GitIdentity(process, snapshot, deadline - System.nanoTime(), stopped).apply(identity, monitor);
                success = true; report = "Git identity updated";
            } else if (request instanceof RepositoryRefs.Change change) {
                token = new GitRefs(process, change.preview().target(), deadline-System.nanoTime(), stopped).run(change, monitor);
                success = true; report = change.label()+" completed";
            } else if (request instanceof RepositoryRestore.Request restore) {
                var restored = new GitComparison(process, deadline-System.nanoTime(), restore.comparison(), stopped, 32*1024*1024).restoreWorking(restore, monitor);
                token=restored.token();success = true; report = "Working file restored from " + restore.source() + " · Index preserved · Recovery: "+restored.recovery();
            } else if (request instanceof RepositoryPatch.Request patch && patch.action() == RepositoryPatch.Action.RESTORE) {
                var content = GitPatch.prepare(process, deadline-System.nanoTime(), patch, stopped);
                var restored = new GitComparison(process, deadline-System.nanoTime(), patch.snapshot().request(), stopped, 32*1024*1024).restorePatch(patch, content, monitor);
                token=restored.token();success = true; report = patch.label() + " completed · Index preserved · Recovery: "+restored.recovery();
            } else throw GitReadContext.invalid("Unsupported repository operation");
        } catch (IOException | InterruptedException | RuntimeException failed) {
            interrupted = Thread.interrupted(); report = description(failed);
        }
        try {
            monitor.phase(RepositoryOperation.Phase.RECONCILING);
            var checked = check(request, token);
            String message = checked.outcome() == RepositoryStage.Outcome.APPLIED ? report + " · " + checked.message()
                : checked.outcome() == RepositoryStage.Outcome.UNCHANGED ? report + (request instanceof RepositoryRefs.Change ? " · selected refs unchanged" : " · HEAD and Index unchanged")
                : report + " · " + checked.message();
            return result(checked, message, interrupted || stopped.getAsBoolean(), success && checked.outcome() == RepositoryStage.Outcome.APPLIED);
        } finally { monitor.phase(RepositoryOperation.Phase.FINISHED); if (interrupted) Thread.currentThread().interrupt(); }
    }
    private RepositoryWrite.Result batch(RepositoryStage.Batch batch, RepositoryOperation.Monitor monitor, BooleanSupplier stopped, long deadline) throws IOException, InterruptedException {
        var tokens = new ArrayList<String>(); var reports = new ArrayList<String>(); boolean success = true;
        for (var file : batch.files()) {
            if (stopped.getAsBoolean() || Thread.currentThread().isInterrupted() || System.nanoTime() >= deadline) {
                tokens.add(""); reports.add("Not attempted"); success = false; continue;
            }
            var run = service.stageOperation(file, monitor, () -> stopped.getAsBoolean() || System.nanoTime() >= deadline);
            tokens.add(run.desiredIndexEntry());
            String report = run.result() instanceof RepositoryStage.Failure failure ? failure.message() : file.label() + " completed";
            reports.add(report); success &= run.result() instanceof RepositoryStage.Staged && run.state().outcome() == RepositoryStage.Outcome.APPLIED;
            byte[] line = (file.target() + ": " + report + "\n").getBytes(StandardCharsets.UTF_8);
            monitor.output(RepositoryOperation.Stream.STDOUT, line, 0, line.length);
            if (run.state().outcome() == RepositoryStage.Outcome.UNKNOWN) {
                while (tokens.size() < batch.files().size()) { tokens.add(""); reports.add("Not attempted; result verification is pending"); }
                break;
            }
        }
        boolean interrupted = Thread.interrupted();
        try {
            monitor.phase(RepositoryOperation.Phase.RECONCILING);
            String token = Base64.getEncoder().encodeToString(String.join("\n", tokens).getBytes(StandardCharsets.UTF_8));
            var checked = checkBatch(batch, token); var items = new ArrayList<RepositoryWrite.Item>();
            for (int i = 0; i < checked.items().size(); i++) {
                var item = checked.items().get(i); items.add(new RepositoryWrite.Item(item.target(), item.outcome(), reports.get(i)));
            }
            long applied = items.stream().filter(item -> item.outcome() == RepositoryStage.Outcome.APPLIED).count();
            return new RepositoryWrite.Result(checked.outcome(), checked.snapshot(), token,
                (stopped.getAsBoolean() || interrupted ? "Stopped · " : "") + batch.label() + ": " + applied + "/" + batch.files().size()
                    + " applied" + (success ? "" : " · review per-file results in Operation details"), "", stopped.getAsBoolean() || interrupted, success, items);
        } finally { monitor.phase(RepositoryOperation.Phase.FINISHED); if (interrupted) Thread.currentThread().interrupt(); }
    }
    RepositoryWrite.Result check(RepositoryWrite.Request request, String token) {
        if (request instanceof RepositoryPatch.Request patch && patch.action() != RepositoryPatch.Action.RESTORE) return check(patch.indexRequest(), token);
        if (request instanceof RepositoryRestore.Request restore) return checkWorking(request, restore.comparison(), restore.version(), token);
        if (request instanceof RepositoryPatch.Request patch) return checkWorking(request, patch.snapshot().request(), patch.snapshot().version(), token);
        boolean interrupted = Thread.interrupted();
        try {
            if (request instanceof RepositoryStage.Request stage) {
                var state = service.stageState(stage, token);
                return new RepositoryWrite.Result(state.outcome(), state.snapshot(), token, state.notice().isEmpty() ? stage.label() : state.notice(), "", false,
                    state.outcome() == RepositoryStage.Outcome.APPLIED, List.of());
            }
            if (request instanceof RepositoryStage.Batch batch) return checkBatch(batch, token);
            var snapshot = ready(request.location());
            if (request instanceof RepositoryCommit.Request commit) {
                var read = new GitReadContext(process, verification, request.location(), () -> false); read.verify(snapshot.head());
                String oid = snapshot.head().objectId();
                boolean sameBranch = (snapshot.head().kind() == commit.head().kind() || commit.head().kind() == RepositorySnapshot.HeadKind.UNBORN && snapshot.head().kind() == RepositorySnapshot.HeadKind.BRANCH) && snapshot.head().name().equals(commit.head().name());
                boolean sameIndex = GitCommit.manifest(read).equals(commit.preview().indexManifest());
                var outcome = !token.isEmpty() ? token.equals(oid) && sameBranch ? RepositoryStage.Outcome.APPLIED : RepositoryStage.Outcome.CHANGED
                    : oid.equals(commit.head().objectId()) && sameBranch && sameIndex ? RepositoryStage.Outcome.UNCHANGED : RepositoryStage.Outcome.CHANGED;
                String details = oid.isEmpty() ? "No commit was created" : "HEAD @" + oid.substring(0, Math.min(12, oid.length()));
                if (token.isEmpty() && !sameIndex) details += " · Index changed; review Git Changes";
                if (!token.isEmpty() && outcome == RepositoryStage.Outcome.CHANGED) details += " · HEAD changed after creating commit @" + token.substring(0, Math.min(12, token.length()));
                if (outcome == RepositoryStage.Outcome.APPLIED) {
                    byte[] tree = read.query(true, "ls-tree", "-r", "-z", "--full-tree", oid);
                    String actual = treeManifest(tree);
                    String expected=commit.messageOnly()?treeManifest(read.query(true,"ls-tree","-r","-z","--full-tree",commit.head().objectId())):commit.preview().indexManifest();
                    if (!actual.equals(expected)) {
                        details += " · committed contents changed during hooks; review actual commit";
                        if(commit.mode()!=RepositoryCommit.Mode.NORMAL)outcome=RepositoryStage.Outcome.CHANGED;
                    }
                    if(commit.messageOnly()&&!sameIndex){outcome=RepositoryStage.Outcome.CHANGED;details+=" · Message only: staged entries changed; review Index";}
                    if(commit.amend()) {
                        var before=GitHistoryRecords.parents(read.object("commit",commit.head().objectId(),128*1024));
                        var after=GitHistoryRecords.parents(read.object("commit",oid,128*1024));
                        if(!before.equals(after)){outcome=RepositoryStage.Outcome.CHANGED;details+=" · amended parents changed";}
                    }
                    if(!commit.preview().mergeHeads().isEmpty()){
                        var expectedParents=new ArrayList<String>();expectedParents.add(commit.head().objectId());expectedParents.addAll(commit.preview().mergeHeads());
                        if(!GitHistoryRecords.parents(read.object("commit",oid,128*1024)).equals(expectedParents)){outcome=RepositoryStage.Outcome.CHANGED;details+=" · merge parents differ from the reviewed inputs";}
                    }
                    if(commit.mode()==RepositoryCommit.Mode.FIXUP) {
                        String expectedSubject="fixup! "+GitReadContext.utf8(read.query(true,"show","-s","--format=%s",commit.fixupTarget().commitId(),"--")).stripTrailing();
                        String subject=GitReadContext.utf8(read.query(true,"show","-s","--format=%s",oid,"--")).stripTrailing();
                        if(!subject.equals(expectedSubject)){outcome=RepositoryStage.Outcome.CHANGED;details+=" · fixup message changed during hooks";}
                    }
                }
                read.verify(snapshot.head());
                return new RepositoryWrite.Result(outcome, snapshot, token, details, token.isEmpty() ? oid : token, false, outcome == RepositoryStage.Outcome.APPLIED, List.of());
            }
            if (request instanceof RepositoryRefs.Change change) return checkRefs(change, token, snapshot);
            var change = (RepositoryIdentity.Change) request;
            var actual = new GitIdentity(process, snapshot, verification, () -> false).read(change.before().scope());
            var outcome = actual.name().equals(change.name()) && actual.email().equals(change.email()) ? RepositoryStage.Outcome.APPLIED
                : actual.version().equals(change.before().version()) ? RepositoryStage.Outcome.UNCHANGED : RepositoryStage.Outcome.CHANGED;
            return new RepositoryWrite.Result(outcome, snapshot, actual.version(), change.target() + " identity checked", "", false, outcome == RepositoryStage.Outcome.APPLIED, List.of());
        } catch (IOException | InterruptedException | RuntimeException failed) {
            return RepositoryWrite.Result.unknown("Result is unknown; Check result before retrying · " + description(failed));
        } finally { if (interrupted) Thread.currentThread().interrupt(); }
    }
    private RepositoryWrite.Result checkWorking(RepositoryWrite.Request request, RepositoryComparison.Request comparison,
            RepositoryComparison.Version expected, String token) {
        try {
            var reader = new GitComparison(process, verification, comparison, () -> false, 32*1024*1024);
            if(!token.isEmpty()){
                var read=new GitReadContext(process,verification,request.location(),()->false);var index=GitChangeState.Index.capture(read);var paths=new LinkedHashSet<>(index.paths());paths.add(comparison.entry().path());
                String environment=GitLocalOperation.hash(GitChangeSandbox.environment(read,paths).toString());String state=GitChangeState.State.capture(read,paths).fingerprint();
                boolean complete=token.equals("working-v2:"+state+":"+environment);
                var snapshot=ready(request.location());var outcome=complete?RepositoryStage.Outcome.APPLIED:RepositoryStage.Outcome.CHANGED;
                return new RepositoryWrite.Result(outcome,snapshot,token,complete?"Index preserved; complete working result and refs verified":"Repository changed after restore; inspect the current state","",false,complete,List.of());
            }
            var snapshot = ready(request.location());
            boolean index = reader.current(new RepositoryComparison.Version(expected.head(), expected.index(), "", -2));
            boolean unchanged = index && (request instanceof RepositoryRestore.Request restore
                ? reader.current(restore) : reader.current(expected));
            var outcome = unchanged ? RepositoryStage.Outcome.UNCHANGED : RepositoryStage.Outcome.CHANGED;
            return new RepositoryWrite.Result(outcome, snapshot, token, index ? "Index preserved; working file checked" : "Repository changed; review actual state", "", false,
                outcome == RepositoryStage.Outcome.APPLIED, List.of());
        } catch (IOException | InterruptedException | RuntimeException failure) {
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            return RepositoryWrite.Result.unknown("Cannot verify the working file; refresh Git Changes");
        }
    }
    private RepositoryWrite.Result checkRefs(RepositoryRefs.Change change,String token,RepositorySnapshot snapshot) throws IOException,InterruptedException {
        var target=change.preview().target();var refs=new GitRefs(process,target,verification,()->false);
        String old=refs.oid(target.ref()),created="",createdRef="",configBefore=refs.configVersion();boolean applied;
        switch(change.action()) {
            case NEW_BRANCH,TRACK,RENAME -> {
                createdRef="refs/heads/"+change.name();created=refs.oid(createdRef);applied=created.equals(target.commitId());
                if(change.action()==RepositoryRefs.Action.RENAME)applied&=old.isEmpty()&&refs.upstream("refs/heads/"+change.name()).equals(change.preview().upstream());
                if(change.action()==RepositoryRefs.Action.TRACK)applied&=refs.upstream("refs/heads/"+change.name()).equals(target.ref());
            }
            case DELETE_BRANCH,DELETE_TAG -> applied=old.isEmpty();
            case UPSTREAM -> applied=old.equals(target.objectId())&&change.upstream()!=null&&refs.upstream(target.ref()).equals(change.upstream().ref());
            case CLEAR_UPSTREAM -> applied=old.equals(target.objectId())&&refs.upstream(target.ref()).isEmpty();
            case CREATE_TAG -> {createdRef="refs/tags/"+change.name();created=refs.oid(createdRef);applied=!token.isEmpty()&&created.equals(token);}
            case SWITCH -> applied=snapshot.head().name().equals(target.name())&&snapshot.head().objectId().equals(target.objectId());
            default -> throw GitReadContext.invalid("Unknown local ref action");
        }
        if(change.switchAfter())applied&=snapshot.head().name().equals(change.name())&&snapshot.head().objectId().equals(target.commitId());
        boolean sameHead=snapshot.head().kind()==target.head().kind()&&snapshot.head().name().equals(target.head().name())&&snapshot.head().objectId().equals(target.head().objectId());
        boolean unchanged=sameHead&&old.equals(target.ref().isEmpty()?"":target.objectId())&&created.isEmpty()&&refs.configVersion().equals(change.preview().configVersion())
            &&(!change.changesFiles()||refs.indexVersion().equals(change.preview().indexVersion()));
        var outcome=applied?RepositoryStage.Outcome.APPLIED:unchanged?RepositoryStage.Outcome.UNCHANGED:RepositoryStage.Outcome.CHANGED;
        new GitReadContext(process,verification,target.location(),()->false).verify(snapshot.head());
        if(!old.equals(refs.oid(target.ref()))||!createdRef.isEmpty()&&!created.equals(refs.oid(createdRef))||!configBefore.equals(refs.configVersion()))
            throw GitReadContext.changed("Refs or configuration changed during result verification");
        return new RepositoryWrite.Result(outcome,snapshot,token,change.label()+" checked · "+outcome.name().toLowerCase(Locale.ROOT),created,false,applied,List.of());
    }
    private RepositoryWrite.Result checkBatch(RepositoryStage.Batch batch, String token) throws IOException, InterruptedException {
        var snapshot = ready(batch.location()); var read = new GitReadContext(process, verification, batch.location(), () -> false);
        read.verify(snapshot.head()); byte[] bytes = read.query(true, "ls-files", "--stage", "-z"); var entries = entries(bytes);
        List<String> desired = token.isEmpty() ? Collections.nCopies(batch.files().size(), "")
            : List.of(new String(Base64.getDecoder().decode(token), StandardCharsets.UTF_8).split("\n", -1));
        if (desired.size() != batch.files().size()) throw GitReadContext.invalid("Invalid batch verification token");
        var items = new ArrayList<RepositoryWrite.Item>();
        for (int i = 0; i < batch.files().size(); i++) {
            var file = batch.files().get(i); String actual = entries.getOrDefault(file.comparison().entry().path(), ""), expected = desired.get(i);
            var outcome = !expected.isEmpty() && (expected.equals("-") ? actual.isEmpty() : expected.equals(actual)) ? RepositoryStage.Outcome.APPLIED
                : actual.equals(file.version().index()) ? RepositoryStage.Outcome.UNCHANGED : RepositoryStage.Outcome.CHANGED;
            var original = file.action() == RepositoryStage.Action.UNSTAGE && file.comparison().entry().index() == RepositorySnapshot.Change.RENAMED
                ? file.comparison().entry().originalPath() : null;
            if (original != null && (outcome == RepositoryStage.Outcome.APPLIED && !entries.getOrDefault(original, "").equals(GitStage.headEntry(read, file.head().objectId(), original))
                || outcome == RepositoryStage.Outcome.UNCHANGED && !entries.getOrDefault(original, "").isEmpty())) outcome = RepositoryStage.Outcome.CHANGED;
            items.add(new RepositoryWrite.Item(file.target(), outcome, outcome.name()));
        }
        read.verify(snapshot.head());
        if (!Arrays.equals(bytes, read.query(true, "ls-files", "--stage", "-z"))) throw GitReadContext.changed("Index changed during verification");
        var outcome = items.stream().anyMatch(item -> item.outcome() == RepositoryStage.Outcome.CHANGED) ? RepositoryStage.Outcome.CHANGED
            : items.stream().anyMatch(item -> item.outcome() == RepositoryStage.Outcome.APPLIED) ? RepositoryStage.Outcome.APPLIED : RepositoryStage.Outcome.UNCHANGED;
        return new RepositoryWrite.Result(outcome, snapshot, token, batch.label() + " checked", "", false, outcome == RepositoryStage.Outcome.APPLIED, items);
    }
    private RepositorySnapshot ready(RepositorySnapshot.Location location) throws IOException {
        var status = service.status(location.workTree(), () -> false);
        if (!(status instanceof RepositoryService.Ready ready) || !ready.snapshot().location().equals(location))
            throw GitReadContext.changed("Cannot verify the original repository");
        return ready.snapshot();
    }
    static RepositoryWrite.Result stage(RepositoryStage.Execution execution) {
        var request = execution.result() instanceof RepositoryStage.Staged done ? done.request() : null;
        String message = execution.result() instanceof RepositoryStage.Failure failure ? failure.message()
            : request.action() == RepositoryStage.Action.STAGE && execution.desiredIndexEntry().equals(request.version().index())
                ? "Index already contains the saved version · " + request.target() : request.label() + " completed · " + request.target();
        if (execution.stopRequested()) message = "Stop requested · " + message;
        if (execution.state().outcome() != RepositoryStage.Outcome.APPLIED) message += " · " + execution.state().outcome().name().toLowerCase(Locale.ROOT);
        return new RepositoryWrite.Result(execution.state().outcome(), execution.state().snapshot(), execution.desiredIndexEntry(), message, "",
            execution.stopRequested(), execution.result() instanceof RepositoryStage.Staged && execution.state().outcome() == RepositoryStage.Outcome.APPLIED, List.of());
    }
    private static RepositoryWrite.Result result(RepositoryWrite.Result before, String message, boolean stopped, boolean succeeded) {
        return new RepositoryWrite.Result(before.outcome(), before.snapshot(), before.token(), message, before.objectId(), stopped, succeeded, before.items());
    }
    static Map<GitPath,String> entries(byte[] bytes) throws IOException {
        var result = new HashMap<GitPath,String>(); int start = 0;
        while (start < bytes.length) {
            int tab = start; while (tab < bytes.length && bytes[tab] != '\t') tab++;
            int end = tab + 1; while (end < bytes.length && bytes[end] != 0) end++;
            if (tab == bytes.length || end == bytes.length) throw GitReadContext.invalid("Malformed index manifest");
            String entry = new String(bytes, start, tab - start, StandardCharsets.US_ASCII);
            var path = new GitPath(Arrays.copyOfRange(bytes, tab + 1, end));
            result.put(path, result.containsKey(path) ? "unmerged" : entry); start = end + 1;
        }
        return result;
    }
    static String treeManifest(byte[] bytes) throws IOException {
        var out = new java.io.ByteArrayOutputStream(); int start = 0;
        while (start < bytes.length) {
            int tab = start; while (tab < bytes.length && bytes[tab] != '\t') tab++;
            int end = tab + 1; while (end < bytes.length && bytes[end] != 0) end++;
            if (tab == bytes.length || end == bytes.length) throw GitReadContext.invalid("Malformed commit tree");
            String[] header = new String(bytes, start, tab - start, StandardCharsets.US_ASCII).split(" ");
            out.writeBytes((header[0] + " " + header[2] + " 0\t").getBytes(StandardCharsets.US_ASCII));
            out.write(bytes, tab + 1, end - tab); start = end + 1;
        }
        return Base64.getEncoder().encodeToString(out.toByteArray());
    }
    private static String description(Exception failure) { return failure instanceof InterruptedException ? "Git interrupted; actual state was checked"
        : failure instanceof GitProcess.Failure ? failure.getMessage() : "Git operation failed: " + GitPath.display(Objects.toString(failure.getMessage(), "unavailable")); }
    private static String safe(byte[] bytes) { String text = GitPath.display(new String(bytes, StandardCharsets.UTF_8)); return text.substring(0, Math.min(1024, text.length())).strip(); }
}
