package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryStash.*;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Native Git owns stash objects, reflogs, index and checkout; all mutations share the write gate. */
final class GitStash {
    private static final int MAX_ENTRIES = 500;
    private final GitCliRepositoryService service;
    private final GitProcess process;
    private final long timeout, writeTimeout;
    private final GitMerge merge;

    GitStash(GitCliRepositoryService service, GitProcess process, long timeout, long writeTimeout) {
        this.service = service; this.process = process; this.timeout = timeout; this.writeTimeout = writeTimeout;
        merge = new GitMerge(service, process, timeout, writeTimeout);
    }
    private GitReadContext reader(RepositorySnapshot.Location location, BooleanSupplier cancelled) {
        return new GitReadContext(process, timeout, location, cancelled, service.readLimits());
    }
    private RepositorySnapshot snapshot(RepositorySnapshot.Location location, BooleanSupplier cancelled) throws IOException {
        var result = service.status(location.workTree(), cancelled);
        if (result instanceof RepositoryService.Ready ready && ready.snapshot().location().equals(location)) return ready.snapshot();
        throw GitReadContext.changed("Repository context is unavailable; Refresh");
    }
    Catalog catalog(RepositoryBranches.Request context, BooleanSupplier cancelled) throws IOException, InterruptedException {
        var snapshot = snapshot(context.location(), cancelled);
        var read = reader(context.location(), cancelled); read.verify(context.head());
        var bytes = list(read);
        var fields = new ArrayList<String>(); int start = 0;
        for (int end = 0; end < bytes.length; end++) if (bytes[end] == 0) {
            fields.add(GitReadContext.utf8(Arrays.copyOfRange(bytes, start, end))); start = end + 1;
        }
        if (start != bytes.length || fields.size() % 5 != 0) throw GitReadContext.invalid("Invalid stash list");
        var entries = new ArrayList<Entry>();
        for (int i = 0; i < fields.size(); i += 5) {
            String oid = fields.get(i), selector = fields.get(i + 1), message = fields.get(i + 3);
            if (!oid.matches("[0-9a-f]{40}|[0-9a-f]{64}") || !selector.matches("stash@\\{[0-9]+}")) throw GitReadContext.invalid("Invalid stash identity");
            long timestamp;
            try { timestamp = Long.parseLong(fields.get(i + 2)); } catch (NumberFormatException invalid) { throw GitReadContext.invalid("Invalid stash date"); }
            String branch = fields.get(i + 4).startsWith("On ") ? fields.get(i + 4).substring(3) : fields.get(i + 4).startsWith("WIP on ") ? fields.get(i + 4).substring(7) : "";
            int colon = branch.indexOf(':'); branch = colon < 0 ? branch : branch.substring(0, colon);
            entries.add(new Entry(selector, oid, timestamp, message, branch));
        }
        read.verify(context.head());
        if (!Arrays.equals(bytes, list(read))) throw GitReadContext.changed("Stash list changed while reading; Refresh");
        boolean truncated = entries.size() > MAX_ENTRIES;
        return new Catalog(snapshot, entries.subList(0, Math.min(MAX_ENTRIES, entries.size())), hash(bytes), truncated);
    }
    private byte[] list(GitReadContext read) throws IOException, InterruptedException {
        return read.query(true, "stash", "list", "--max-count=" + (MAX_ENTRIES + 1), "-z", "--encoding=UTF-8", "--format=%H%x00%gd%x00%ct%x00%gs%x00%s");
    }
    private Catalog current(Catalog expected, Entry entry, BooleanSupplier cancelled) throws IOException, InterruptedException {
        var actual = catalog(new RepositoryBranches.Request(expected.snapshot().location(), expected.snapshot().head()), cancelled);
        if (!actual.version().equals(expected.version())) throw GitReadContext.changed("Stash list changed; Refresh and select the entry again");
        if (entry != null && (!entry.equals(actual.selected(entry.selector())) || !expected.entries().contains(entry)))
            throw GitReadContext.changed("Selected stash changed; Refresh");
        return actual;
    }
    View view(Catalog expected, Entry entry, BooleanSupplier cancelled) throws IOException, InterruptedException {
        var catalog = current(expected, Objects.requireNonNull(entry), cancelled);
        var read = reader(catalog.snapshot().location(), cancelled);
        var parents = GitHistoryRecords.parents(read.object("commit", entry.objectId(), 128 * 1024));
        if (parents.size() < 2 || parents.size() > 3) throw GitReadContext.invalid("Object is not a supported stash commit");
        var sections = new ArrayList<Section>();
        sections.add(section(read, Part.INDEX, parents.get(0), parents.get(1)));
        sections.add(section(read, Part.WORKTREE, parents.get(1), entry.objectId()));
        if (parents.size() == 3) sections.add(section(read, Part.UNTRACKED, "", parents.get(2)));
        current(catalog, entry, cancelled);
        return new View(catalog, entry, parents.get(0), parents.get(1), parents.size() == 3 ? parents.get(2) : "", sections);
    }
    private Section section(GitReadContext read, Part part, String before, String after) throws IOException, InterruptedException {
        var changes = GitTreeReader.changes(read, before, after, service.readLimits().entries());
        return new Section(part, before, after, changes.changes(), changes.truncated());
    }
    FileDiff file(FileRequest request, BooleanSupplier cancelled) throws IOException, InterruptedException {
        current(request.view().catalog(), request.view().entry(), cancelled);
        var read = reader(request.view().catalog().snapshot().location(), cancelled);
        var section = request.section();
        var actual = GitTreeReader.changes(read, section.before(), section.after(), service.readLimits().entries());
        if (!actual.changes().contains(request.change())) throw GitReadContext.changed("Stash file is no longer available");
        var text = GitTreeReader.text(read, request.change(), section.part().label() + " · before", section.part().label() + " · saved");
        current(request.view().catalog(), request.view().entry(), cancelled);
        return new FileDiff(request, text);
    }
    Plan prepare(Selection selection, BooleanSupplier cancelled) throws IOException, InterruptedException {
        // Status may invoke clean filters. Admit the attribute environment before reading it.
        var admission=reader(selection.catalog().snapshot().location(),cancelled);
        GitChangeSandbox.attributes(admission,GitChangeState.Index.capture(admission).paths());
        var catalog = current(selection.catalog(), selection.entry(), cancelled);
        selection = new Selection(catalog,selection.entry(),selection.action(),selection.message(),selection.paths(),selection.includeUntracked(),selection.keepIndex(),selection.restoreIndex(),selection.branch(),selection.allSaved());
        var snapshot = catalog.snapshot(); var read = reader(snapshot.location(), cancelled);
        if (catalog.truncated()) throw GitReadContext.invalid("Stash list exceeds 500 entries; manage older entries with Git first");
        if (selection.action() != Action.CREATE && selection.entry() == null) throw GitReadContext.invalid("Select a stash entry");
        if (selection.action() == Action.DROP) {
            var view=view(catalog,selection.entry(),cancelled);var paths=new LinkedHashSet<GitPath>();
            if(view.sections().stream().anyMatch(Section::truncated))throw GitReadContext.invalid("Stash recovery requires a complete file list");
            for(var section:view.sections())for(var change:section.changes()){if(change.beforePath()!=null)paths.add(change.beforePath());if(change.afterPath()!=null)paths.add(change.afterPath());}
            var draft=new Plan(selection,"",List.copyOf(paths),List.of(),"","","","","");
            var prepared=GitStashRecipe.prepare(process,read,draft,timeout);
            return new Plan(selection,"",List.copyOf(paths),List.of(),"","","","","",prepared);
        }
        if (snapshot.head().objectId().isEmpty()) throw GitReadContext.invalid("Create the first commit before using Stash");
        var operation = merge.state(new RepositoryBranches.Request(snapshot.location(), snapshot.head()), cancelled);
        if (operation.active()) throw GitReadContext.invalid("Finish or resolve the current Git operation before using Stash");
        if (snapshot.truncated()) throw GitReadContext.invalid("Status is incomplete; increase the entry limit");
        if (snapshot.entries().stream().anyMatch(e -> e.submodule().present())) throw GitReadContext.invalid("Submodule changes require separate handling; nested repositories are kept");
        String baseObject = snapshot.head().objectId();
        var paths = new LinkedHashSet<GitPath>();
        if (selection.action() == Action.CREATE) {
            if (selection.message().length() > 4096 || selection.message().indexOf('\0') >= 0) throw GitReadContext.invalid("Stash message exceeds 4096 characters or contains NUL");
            var candidates = new LinkedHashSet<>(selection.paths());
            if (selection.allSaved()) for (var entry : snapshot.entries()) {
                candidates.add(entry.path()); if (entry.originalPath()!=null) candidates.add(entry.originalPath());
            }
            // A selected rename is one logical file; Review must include both endpoints explicitly.
            boolean expanded;
            do {
                expanded = false;
                for (var entry : snapshot.entries()) if (entry.originalPath() != null
                    && (entry.index() == RepositorySnapshot.Change.RENAMED || entry.workTree() == RepositorySnapshot.Change.RENAMED)
                    && (candidates.contains(entry.path()) || candidates.contains(entry.originalPath()))) {
                    expanded |= candidates.add(entry.path()); expanded |= candidates.add(entry.originalPath());
                }
            } while (expanded);
            var trackedPaths = new HashSet<GitPath>();
            byte[] cached = read.query(true, "ls-files", "--cached", "-z"); int start = 0;
            for (int end = 0; end < cached.length; end++) if (cached[end] == 0) {
                trackedPaths.add(new GitPath(Arrays.copyOfRange(cached, start, end))); start = end + 1;
            }
            var untracked = new HashSet<GitPath>();
            for (var entry : snapshot.entries()) {
                if (entry.untracked()) untracked.add(entry.path());
                else { trackedPaths.add(entry.path()); if (entry.originalPath()!=null) trackedPaths.add(entry.originalPath()); }
            }
            for (var path : candidates) {
                path.utf8().orElseThrow(() -> GitReadContext.invalid("Stash scope requires UTF-8 paths"));
                if (trackedPaths.contains(path) || selection.includeUntracked() && untracked.contains(path)) paths.add(path);
            }
            if (paths.isEmpty()) throw GitReadContext.invalid("No saved changes in this scope; save the document first");
        } else {
            var view = view(catalog, selection.entry(), cancelled);
            baseObject = view.base();
            if (view.sections().stream().anyMatch(Section::truncated)) throw GitReadContext.invalid("Stash file list is incomplete; increase the entry limit");
            for (var section : view.sections()) for (var change : section.changes()) {
                if (change.beforeMode().equals("160000") || change.afterMode().equals("160000")) throw GitReadContext.invalid("Stash contains submodule changes; use external Git");
                if (change.beforePath() != null) paths.add(change.beforePath());
                if (change.afterPath() != null) paths.add(change.afterPath());
            }
            if (selection.action() == Action.BRANCH) {
                String branch = selection.branch();
                if (!RepositoryRefs.validName(branch) || read.run(true, "check-ref-format", "--branch", branch).exitCode() != 0) throw GitReadContext.invalid("Enter a valid new branch name");
                if (read.run(true, "show-ref", "--verify", "--quiet", "refs/heads/" + branch).exitCode() == 0) throw GitReadContext.invalid("Branch already exists");
                if (snapshot.entries().stream().anyMatch(e -> !e.untracked())) throw GitReadContext.invalid("Commit or stash saved tracked changes before creating a branch from Stash");
                var changes = GitTreeReader.changes(read, snapshot.head().objectId(), view.base(), service.readLimits().entries());
                if (changes.truncated()) throw GitReadContext.invalid("Branch checkout exceeds the entry limit");
                for (var change : changes.changes()) {
                    if (change.beforePath() != null) paths.add(change.beforePath());
                    if (change.afterPath() != null) paths.add(change.afterPath());
                }
            }
        }
        protectCheckout(read,selection.action(),snapshot,List.copyOf(paths));
        var verification = new LinkedHashSet<>(paths);
        for (var entry : snapshot.entries()) { verification.add(entry.path()); if (entry.originalPath() != null) verification.add(entry.originalPath()); }
        String flags = GitWorkingFiles.flagsManifest(read);
        // Status deliberately hides these paths, but an operation must still preserve their saved bytes.
        GitWorkingFiles.flags(flags).forEach((path, flag) -> { if (flag != 'H') verification.add(path); });
        if (verification.size() > 10000) throw GitReadContext.invalid("Stash verification exceeds 10000 paths");
        String manifest = GitCommit.manifest(read), working = merge.workingVersion(read, List.copyOf(verification));
        current(catalog, selection.entry(), cancelled);
        if (!manifest.equals(GitCommit.manifest(read)) || !flags.equals(GitWorkingFiles.flagsManifest(read)) || !operation.metadataVersion().equals(GitMerge.metadataVersion(read))) throw GitReadContext.changed("Repository changed during Review");
        String outside = merge.workingVersion(read, verification.stream().filter(path -> !paths.contains(path)).toList());
        var draft=new Plan(selection, baseObject, List.copyOf(paths), List.copyOf(verification), manifest, flags, working, operation.metadataVersion(), outside);
        var prepared=GitStashRecipe.prepare(process,read,draft,timeout);
        current(catalog,selection.entry(),cancelled);
        return new Plan(selection,baseObject,draft.paths(),draft.verificationPaths(),manifest,flags,working,operation.metadataVersion(),outside,prepared);
    }
    private void validate(Plan plan, BooleanSupplier cancelled) throws IOException, InterruptedException {
        var actual=current(plan.selection().catalog(), plan.selection().entry(), cancelled);
        if (!plan.changesFiles()) return;
        if(!actual.snapshot().entries().equals(plan.selection().catalog().snapshot().entries()))
            throw GitReadContext.changed("Saved change list changed after Review; review the scope again");
        var read = reader(plan.location(), cancelled);
        protectCheckout(read,plan.action(),actual.snapshot(),plan.paths());
        if (!plan.indexManifest().equals(GitCommit.manifest(read)) || !plan.indexFlagsManifest().equals(GitWorkingFiles.flagsManifest(read)) || !plan.operationVersion().equals(GitMerge.metadataVersion(read))
                || !plan.workingVersion().equals(merge.workingVersion(read, plan.verificationPaths())))
            throw GitReadContext.changed("Saved files, index or operation changed after Review; review again");
    }
    private void protectCheckout(GitReadContext read,Action action,RepositorySnapshot snapshot,List<GitPath> paths)
            throws IOException,InterruptedException {
        if(action==Action.DROP)return;
        // Create deliberately saves selected untracked files. Its other paths may be restored from HEAD.
        var untracked=action==Action.CREATE?snapshot.entries().stream().filter(RepositorySnapshot.Entry::untracked)
            .map(RepositorySnapshot.Entry::path).collect(java.util.stream.Collectors.toSet()):Set.<GitPath>of();
        GitLocalOperation.protectCheckout(read,paths.stream().filter(path->!untracked.contains(path)).toList());
    }
    RepositoryWrite.Result write(Plan plan, RepositoryOperation.Monitor monitor, BooleanSupplier cancelled) {
        monitor.phase(RepositoryOperation.Phase.QUEUED);
        long deadline = System.nanoTime() + writeTimeout; boolean[] attempted = {false};
        try {
            return GitWriteCoordinator.run(Path.of(URI.create(plan.location().commonDirectory())), deadline, cancelled, () -> {
                var admission=reader(plan.location(),cancelled);GitChangeSandbox.attributes(admission,GitChangeState.Index.capture(admission).paths());
                validate(plan, cancelled); monitor.phase(RepositoryOperation.Phase.RUNNING);
                protectCheckout(reader(plan.location(),cancelled),plan.action(),plan.selection().catalog().snapshot(),plan.paths());
                if(!(plan.preparation() instanceof GitPreparedChange prepared))throw GitReadContext.changed("A prepared Git result is required; Review again");
                if(plan.action()==Action.CREATE&&prepared.candidate.objectId().isEmpty())throw GitReadContext.invalid("No saved changes in the reviewed Stash scope; save the document first");
                var read=new GitReadContext(process,deadline-System.nanoTime(),plan.location(),cancelled,service.readLimits());
                var executor=new GitChangeExecutor(process,read,deadline,cancelled,monitor);
                var execution=executor.publish(prepared,plan.label(),plan.selection().entry()==null?"":plan.selection().entry().objectId(),()->validate(plan,cancelled),()->attempted[0]=true);
                boolean success=execution.verified()!=null&&!execution.conflicts();String diagnostic=execution.message();
                if(success&&(plan.action()==Action.APPLY_DROP||plan.action()==Action.BRANCH||plan.action()==Action.DROP)){
                    executor.finalizeChange(prepared,execution,verified->{
                        if(prepared.finalization==null)throw GitReadContext.changed("No prepared stash record removal; stash retained");
                        attempted[0]=true;
                        prepared.finalization.publish(process,read,prepared,verified,execution.journal(),deadline,cancelled);
                    });
                }
                monitor.phase(RepositoryOperation.Phase.RECONCILING);
                return reconcile(plan, success, diagnostic, cancelled.getAsBoolean());
            });
        } catch (IOException | InterruptedException | RuntimeException failure) {
            boolean interrupted = Thread.interrupted();
            try {
                String message = GitNetworkSecrets.display(failure.getMessage() == null ? "Stash operation stopped" : failure.getMessage());
                if (!attempted[0]) return new RepositoryWrite.Result(RepositoryStage.Outcome.UNCHANGED, null, "", message, "", cancelled.getAsBoolean() || interrupted, false, List.of());
                return reconcile(plan, false, message, cancelled.getAsBoolean() || interrupted);
            } finally { if (interrupted) Thread.currentThread().interrupt(); }
        } finally { plan.close();monitor.phase(RepositoryOperation.Phase.FINISHED); }
    }
    private record Observed(RepositorySnapshot snapshot, Catalog catalog, String manifest, String flags, String working, String operation, String digest) {}
    private Observed observe(Plan plan) throws IOException, InterruptedException {
        var admission=reader(plan.location(),()->false);GitChangeSandbox.attributes(admission,GitChangeState.Index.capture(admission).paths());
        var snapshot = snapshot(plan.location(), () -> false);
        var catalog = catalog(new RepositoryBranches.Request(snapshot.location(), snapshot.head()), () -> false);
        var read = reader(snapshot.location(), () -> false);
        String manifest = plan.changesFiles() ? GitCommit.manifest(read) : "";
        String flags = plan.changesFiles() ? GitWorkingFiles.flagsManifest(read) : "";
        String working = plan.changesFiles() ? merge.workingVersion(read, plan.verificationPaths()) : "";
        String operation = plan.changesFiles() ? GitMerge.metadataVersion(read) : "";
        String digest = hash((snapshot.head().kind() + "\0" + snapshot.head().name() + "\0" + snapshot.head().objectId() + "\0" + catalog.version() + "\0" + manifest + "\0" + flags + "\0" + working + "\0" + operation
            + "\0" + (plan.changesFiles() ? snapshot.entries() : "")).getBytes(StandardCharsets.UTF_8));
        return new Observed(snapshot, catalog, manifest, flags, working, operation, digest);
    }
    private boolean unchanged(Plan plan, Observed now) throws IOException,InterruptedException {
        if(plan.preparation() instanceof GitPreparedChange prepared)return prepared.originalResult(reader(plan.location(),()->false));
        return sameHead(plan.head(), now.snapshot().head()) && plan.selection().catalog().version().equals(now.catalog().version())
            && (!plan.changesFiles() || plan.indexManifest().equals(now.manifest()) && plan.indexFlagsManifest().equals(now.flags()) && plan.workingVersion().equals(now.working()) && plan.operationVersion().equals(now.operation())
                && plan.selection().catalog().snapshot().entries().equals(now.snapshot().entries()));
    }
    private boolean achieved(Plan plan, Observed now) throws IOException, InterruptedException {
        if(!(plan.preparation() instanceof GitPreparedChange prepared)||!prepared.currentResult(reader(plan.location(),()->false)))return false;
        var before = plan.selection().catalog().entries(); var after = now.catalog().entries();
        if (plan.action() == Action.CREATE) {
            if (!sameHead(plan.head(), now.snapshot().head()) || after.size() != before.size() + 1 || !sameEntries(before, after.subList(1, after.size()))) return false;
            var read = reader(plan.location(), () -> false);
            var parents = GitHistoryRecords.parents(read.object("commit", after.getFirst().objectId(), 128 * 1024));
            if (parents.size() < 2 || !parents.getFirst().equals(plan.head().objectId())) return false;
            return after.getFirst().objectId().equals(prepared.candidate.objectId());
        }
        if (plan.action() == Action.APPLY) return plan.selection().catalog().version().equals(now.catalog().version());
        var retained = new ArrayList<>(before); retained.remove(plan.selection().entry());
        if (!sameEntries(retained, after)) return false;
        if (plan.action() == Action.BRANCH) {
            var parents = GitHistoryRecords.parents(reader(plan.location(), () -> false).object("commit", plan.selection().entry().objectId(), 128 * 1024));
            return now.snapshot().head().kind() == RepositorySnapshot.HeadKind.BRANCH && now.snapshot().head().name().equals(plan.selection().branch())
                && now.snapshot().head().objectId().equals(parents.getFirst()) && now.snapshot().entries().stream().noneMatch(RepositorySnapshot.Entry::conflict);
        }
        return sameHead(plan.head(), now.snapshot().head()) && (plan.action() == Action.DROP || now.snapshot().entries().stream().noneMatch(RepositorySnapshot.Entry::conflict));
    }
    private RepositoryWrite.Result reconcile(Plan plan, boolean exitedSuccessfully, String diagnostic, boolean stopped) {
        try {
            var now = observe(plan); boolean success = exitedSuccessfully && achieved(plan, now);
            var outcome = success ? RepositoryStage.Outcome.APPLIED : unchanged(plan, now) ? RepositoryStage.Outcome.UNCHANGED : RepositoryStage.Outcome.CHANGED;
            String oid = plan.action() == Action.CREATE && now.catalog().entries().size() > plan.selection().catalog().entries().size()
                ? now.catalog().entries().getFirst().objectId() : plan.selection().entry() == null ? "" : plan.selection().entry().objectId();
            long conflicts = now.snapshot().entries().stream().filter(RepositorySnapshot.Entry::conflict).count();
            String detail = success ? plan.label() + " completed" : outcome == RepositoryStage.Outcome.UNCHANGED ? "No changes applied" : "Git changed files, index or refs; inspect the actual result";
            if (conflicts != 0) detail += " · " + conflicts + " conflict(s); open Conflicts to resolve · stash retained";
            if (plan.selection().entry() != null && now.catalog().entries().stream().anyMatch(e -> e.objectId().equals(plan.selection().entry().objectId()))) detail += " · selected stash retained";
            String token = outcome.name() + "|" + now.digest() + "|" + oid;
            if(plan.preparation() instanceof GitPreparedChange prepared&&!prepared.recovery.isEmpty())detail+=" · Recovery: "+prepared.recovery;
            return new RepositoryWrite.Result(outcome, now.snapshot(), token, (diagnostic.isEmpty() ? "" : diagnostic + " · ") + detail, oid, stopped, success, List.of(new RepositoryWrite.Item(plan.target(), outcome, detail)));
        } catch (IOException | InterruptedException | RuntimeException failure) {
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            return RepositoryWrite.Result.unknown("Stash result cannot be verified; Check result before retrying: " + GitNetworkSecrets.display(failure.getMessage() == null ? "read failed" : failure.getMessage())+(plan.preparation() instanceof GitPreparedChange prepared&&!prepared.recovery.isEmpty()?" · Recovery: "+prepared.recovery:""));
        }
    }
    RepositoryWrite.Result check(Plan plan, String token) {
        try {
            var now = observe(plan); String[] proof = token.split("\\|", -1);
            if (proof.length == 3 && proof[1].equals(now.digest())&&achieved(plan,now)) {
                var outcome = RepositoryStage.Outcome.APPLIED;
                return new RepositoryWrite.Result(outcome, now.snapshot(), token, "Stash result verified against current Git state", proof[2], false, outcome == RepositoryStage.Outcome.APPLIED, List.of());
            }
            var outcome = unchanged(plan, now) ? RepositoryStage.Outcome.UNCHANGED : RepositoryStage.Outcome.CHANGED;
            return new RepositoryWrite.Result(outcome, now.snapshot(), "", "Actual stash list, files, index and branch read; " + (outcome == RepositoryStage.Outcome.UNCHANGED ? "unchanged" : "changed; inspect before a new action"), "", false, false, List.of());
        } catch (IOException | InterruptedException | RuntimeException failure) {
            if (failure instanceof InterruptedException) Thread.currentThread().interrupt();
            return RepositoryWrite.Result.unknown("Cannot verify Stash result; refresh repository state");
        }
    }
    private static boolean sameHead(RepositorySnapshot.Head a, RepositorySnapshot.Head b) { return a.kind() == b.kind() && a.name().equals(b.name()) && a.objectId().equals(b.objectId()); }
    private static boolean sameEntries(List<Entry> a, List<Entry> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) if (!a.get(i).objectId().equals(b.get(i).objectId()) || a.get(i).timestamp() != b.get(i).timestamp() || !a.get(i).message().equals(b.get(i).message())) return false;
        return true;
    }
    private static String hash(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
}
