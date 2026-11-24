package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;
import java.util.function.BooleanSupplier;

/**
 * Native Git owns refs, reflogs and sequencer state, but never receives the live worktree/index.
 * Its complete file result is published by the same no-clobber publisher as prepared changes.
 * A failed publication retains the native state and both file versions; it cannot authorize retry.
 */
final class GitNativeCheckout {
    static final long MAX_BYTES = 512L * 1024 * 1024;
    private static final ThreadLocal<ArrayList<Path>> RECOVERY = new ThreadLocal<>();
    static void recovery(Path directory) { if(RECOVERY.get()!=null)RECOVERY.get().add(directory); }
    static RepositoryWrite.Result result(RepositoryWrite.Request request, java.util.function.Supplier<RepositoryWrite.Result> action) {
        boolean owner = RECOVERY.get() == null;
        if (owner) RECOVERY.set(new ArrayList<>());
        try {
            try { requireSettled(Path.of(java.net.URI.create(request.location().gitDirectory()))); }
            catch (IOException refused) { request.close();return RepositoryWrite.Result.unknown(refused.getMessage()); }
            var result = action.get();
            String message = result.message();
            for (Path path : RECOVERY.get()) if (!message.contains(path.toUri().toString())) message += " · Recovery: " + path.toUri();
            try { requireSettled(Path.of(java.net.URI.create(request.location().gitDirectory())));
                for(Path saved:RECOVERY.get())if(saved.getParent().getFileName().toString().equals("operations"))requireSettled(saved.getParent().getParent().getParent()); }
            catch (IOException pending) { return new RepositoryWrite.Result(RepositoryStage.Outcome.UNKNOWN, result.snapshot(), "", message + " · " + pending.getMessage(), result.objectId(), result.stopped(), false, result.items()); }
            return new RepositoryWrite.Result(result.outcome(), result.snapshot(), result.token(), message, result.objectId(), result.stopped(), result.succeeded(), result.items());
        } finally { if (owner) RECOVERY.remove(); }
    }
    @FunctionalInterface interface Command { GitProcess.Output run(Path worktree, Path index) throws IOException, InterruptedException; }
    private GitNativeCheckout() {}

    static GitProcess.Output run(GitProcess process, GitReadContext read, Collection<GitPath> scope,
            GitChangeExecutor.Revalidate validate, boolean editUntracked, String label, long deadline,
            BooleanSupplier stop, RepositoryOperation.Monitor monitor, Command command) throws IOException, InterruptedException {
        requireSettled(read.gitDirectory()); validate.run();
        var beforeIndex = GitChangeState.Index.capture(read);
        var paths = new LinkedHashSet<>(beforeIndex.paths()); paths.addAll(scope);
        byte[] others=read.query(true,"ls-files","--others","--exclude-standard","-z");int start=0;
        for(int end=0;end<others.length;end++)if(others[end]==0){paths.add(new GitPath(Arrays.copyOfRange(others,start,end)));start=end+1;}
        if(start!=others.length)throw GitReadContext.invalid("Incomplete untracked checkout inputs");
        var attributes=new LinkedHashSet<GitPath>();
        for(var name:paths){byte[] bytes=name.bytes();attributes.add(new GitPath(".gitattributes".getBytes(java.nio.charset.StandardCharsets.UTF_8)));
            for(int at=0;at<bytes.length;at++)if(bytes[at]=='/'){var input=new ByteArrayOutputStream();input.write(bytes,0,at+1);input.writeBytes(".gitattributes".getBytes(java.nio.charset.StandardCharsets.UTF_8));attributes.add(new GitPath(input.toByteArray()));}}
        for(var name:attributes)if(Files.exists(GitWorkingFiles.path(read,name),LinkOption.NOFOLLOW_LINKS))paths.add(name);
        // Reject unsupported recovery layouts before native Git is allowed to update metadata.
        var store = GitChangeJournal.store(read);
        for (var path : paths) {
            Path file = GitWorkingFiles.path(read, path);
            if (Files.exists(file, LinkOption.NOFOLLOW_LINKS) && !Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS)
                    && !Files.getFileStore(file.getParent()).equals(Files.getFileStore(store)))
                throw GitReadContext.invalid("Atomic checkout recovery across filesystems is unavailable; use native Git");
        }
        var journal = GitChangeJournal.nativeCheckout(read, label);
        recovery(journal.directory);
        Path originalIndex = read.gitDirectory().resolve("index"), lock = originalIndex.resolveSibling("index.lock");
        Path pending = read.gitDirectory().resolve("tuink/checkout-pending");
        boolean acquired = false, started = false, completed = false;
        boolean[] filesAttempted={false};Map<String,byte[]> metadataBefore=null;
        GitChangeState.Refs refsBefore=null;
        byte[] indexBefore=null;boolean indexWasPresent=false;
        String recovery = " · Recovery: " + journal.directory.toUri();
        try (var channel = FileChannel.open(lock, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            acquired = true; validate.run();
            var before = GitChangeState.FilesState.capture(read, paths, journal.directory.resolve("before"), MAX_BYTES, MAX_BYTES);
            var refs = GitChangeState.Refs.capture(read);
            refsBefore=refs;
            metadataBefore=metadata(read);
            journal.files("before", before); journal.references("Before", refs); journal.metadata("before", metadataBefore);
            archiveIndex(process,read,beforeIndex,journal.directory.resolve("before-objects.pack"),deadline,stop);
            Path savedIndex = journal.directory.resolve("before.index");
            boolean indexExisted = Files.exists(originalIndex, LinkOption.NOFOLLOW_LINKS);
            indexWasPresent=indexExisted;indexBefore=indexExisted?GitLocalOperation.fileBytes(originalIndex,32*1024*1024):null;
            if (indexExisted) GitChangeJournal.copy(originalIndex, journal.directory.resolve("before.raw.index"));
            Path work = Files.createDirectory(journal.directory.resolve("checkout")), index = journal.directory.resolve("native.index");
            if (indexExisted) Files.copy(journal.directory.resolve("before.raw.index"), index);
            else {
                var empty = process.checkoutIndex(read, work, index, new byte[0], List.of("read-tree", "--empty"), deadline, stop, RepositoryOperation.Monitor.NONE);
                GitChangeSandbox.require(empty, "Cannot initialize checkout index");
            }
            for (var entry : before.entries().entrySet()) {
                read.check(); var file = entry.getValue(); Path target = path(work, entry.getKey());
                if (file.identity().kind() == GitChangeState.Kind.ABSENT) continue;
                Files.createDirectories(target.getParent());
                if (file.identity().kind() == GitChangeState.Kind.DIRECTORY) Files.createDirectories(target);
                else Files.copy(file.artifact(), target, LinkOption.NOFOLLOW_LINKS, StandardCopyOption.COPY_ATTRIBUTES);
            }
            // Git scripts and hooks which discover .git must stay on the same native administration.
            Files.createSymbolicLink(work.resolve(".git"), read.gitDirectory());
            var refresh = process.checkoutIndex(read, work, index, new byte[0], List.of("-c", "core.hooksPath=" + journal.directory.resolve("no-hooks"), "update-index", "--no-split-index", "--refresh"), deadline, stop, RepositoryOperation.Monitor.NONE);
            if (refresh.exitCode() != 0 && refresh.exitCode() != 1) GitChangeSandbox.require(refresh, "Cannot refresh protected checkout");
            if(indexExisted)GitChangeJournal.copy(index,savedIndex);
            if (!beforeIndex.equals(GitChangeState.Index.capture(read, index))
                    || !before.identities().equals(GitChangeState.FilesState.capture(read, paths, null, MAX_BYTES, MAX_BYTES).identities()))
                throw GitReadContext.changed("Checkout inputs changed while preparing recovery");
            validate.run();
            journal.state("PREPARED");
            Files.writeString(pending, journal.directory.getFileName().toString(), StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
            GitChangeJournal.forceFile(pending); GitChangeJournal.forceDirectory(pending.getParent()); started = true;
            GitProcess.Output output = null; Exception interrupted = null;
            try { output = command.run(work, index); }
            catch (IOException | InterruptedException failure) { interrupted = failure; }
            // Once native metadata may have changed, reconcile its actual file result even after Stop.
            // No command is rerun and no external edit is rolled back.
            boolean wasInterrupted = Thread.interrupted();
            try {
                long reconcileDeadline = Math.max(deadline, System.nanoTime() + java.util.concurrent.TimeUnit.SECONDS.toNanos(15));
                var actualRead = new GitReadContext(process, reconcileDeadline - System.nanoTime(), read.location(), () -> false);
                var privateRead = new GitReadContext(process, reconcileDeadline - System.nanoTime(),
                    new RepositorySnapshot.Location(work.toUri().toString(), read.location().gitDirectory(), read.location().commonDirectory()), () -> false);
                var afterIndex = GitChangeState.Index.capture(actualRead, index);
                paths.addAll(afterIndex.paths()); paths.addAll(files(work, actualRead));
                var originals = new LinkedHashMap<>(before.entries());
                for (var name : paths) originals.putIfAbsent(name, absent());
                before = new GitChangeState.FilesState(originals);
                var result = GitChangeState.FilesState.capture(privateRead, paths, journal.directory.resolve("expected"), MAX_BYTES, MAX_BYTES);
                journal.files("before", before); journal.files("expected", result);
                journal.references("Expected", GitChangeState.Refs.capture(actualRead)); journal.metadata("expected", metadata(actualRead));
                archiveIndex(process,actualRead,afterIndex,journal.directory.resolve("expected-objects.pack"),reconcileDeadline,()->false);
                GitChangeJournal.copy(index, journal.directory.resolve("expected.index"));
                var changed = GitFilePublication.changedPaths(before.identities(), result.identities()); journal.displaced(changed);
                journal.state("NATIVE_FINISHED");
                if (!editUntracked) for (var name : changed) if (!beforeIndex.paths().contains(name)
                        && before.entries().get(name).identity().kind() != GitChangeState.Kind.ABSENT)
                    throw GitReadContext.changed("Native checkout would replace an untracked path; working files retained");
                if (indexExisted ? !Arrays.equals(indexBefore, Files.readAllBytes(originalIndex))
                        : Files.exists(originalIndex, LinkOption.NOFOLLOW_LINKS))
                    throw GitReadContext.changed("Live index changed during protected checkout");
                monitor.phase(RepositoryOperation.Phase.PUBLISHING);
                journal.state("PUBLISHING");
                GitFilePublication.publish(actualRead, before.identities(), result, journal.directory.resolve("displaced"), () -> filesAttempted[0]=true);
                if (!beforeIndex.equals(afterIndex)) {
                    var refreshed = process.checkoutIndex(actualRead, read.root(), index, new byte[0], List.of("-c", "core.hooksPath=" + journal.directory.resolve("no-hooks"), "update-index", "--refresh"), reconcileDeadline, () -> false, RepositoryOperation.Monitor.NONE);
                    if (refreshed.exitCode() != 0 && refreshed.exitCode() != 1) GitChangeSandbox.require(refreshed, "Cannot refresh published checkout index");
                    if (!afterIndex.equals(GitChangeState.Index.capture(actualRead, index))) throw GitReadContext.changed("Publication changed logical index state");
                    var bytes = ByteBuffer.wrap(GitLocalOperation.fileBytes(index, 32 * 1024 * 1024));
                    while (bytes.hasRemaining()) channel.write(bytes); channel.force(true);
                    if (indexExisted && Files.getFileStore(originalIndex).supportsFileAttributeView("posix")) Files.setPosixFilePermissions(lock, Files.getPosixFilePermissions(originalIndex, LinkOption.NOFOLLOW_LINKS));
                    channel.close(); Files.move(lock, originalIndex, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
                    GitChangeJournal.forceDirectory(originalIndex.getParent()); acquired = false;
                }
                if (!result.identities().equals(GitChangeState.FilesState.capture(actualRead, paths, null, MAX_BYTES, MAX_BYTES).identities())
                        || !afterIndex.equals(GitChangeState.Index.capture(actualRead)))
                    throw GitReadContext.changed("Published checkout changed during verification");
                journal.state("COMPLETED");
                if(!Files.readString(pending).equals(journal.directory.getFileName().toString()))throw GitReadContext.changed("Checkout recovery marker changed; retained for inspection");
                Files.delete(pending); GitChangeJournal.forceDirectory(pending.getParent()); completed = true;
                if (interrupted instanceof InterruptedException) throw new InterruptedException("Native checkout stopped; actual state reconciled");
                if (interrupted instanceof IOException failure) throw failure;
                byte[] message = ((output == null ? "" : new String(output.stderr(), java.nio.charset.StandardCharsets.UTF_8)) + recovery).getBytes(java.nio.charset.StandardCharsets.UTF_8);
                return new GitProcess.Output(output.exitCode(), output.stdout(), message, output.stdoutTruncated(), output.stderrTruncated());
            } finally { if (wasInterrupted) Thread.currentThread().interrupt(); }
        } catch (IOException | InterruptedException | RuntimeException failure) {
            // Pure candidate/refused commands need no manual recovery when nothing was published
            // and native metadata/index are provably unchanged. Never infer this from exit status.
            if(started&&!completed&&!filesAttempted[0]&&metadataBefore!=null) {
                boolean wasInterrupted=Thread.interrupted();
                try {
                    var actual=new GitReadContext(process,java.util.concurrent.TimeUnit.SECONDS.toNanos(5),read.location(),()->false);
                    boolean sameIndex=indexWasPresent?Arrays.equals(indexBefore,GitLocalOperation.fileBytes(originalIndex,32*1024*1024)):!Files.exists(originalIndex,LinkOption.NOFOLLOW_LINKS);
                    var now=metadata(actual);boolean same=metadataBefore.keySet().equals(now.keySet());
                    if(same)for(String name:metadataBefore.keySet())if(!Arrays.equals(metadataBefore.get(name),now.get(name))){same=false;break;}
                    if(sameIndex&&same&&Objects.equals(refsBefore,GitChangeState.Refs.capture(actual))&&Files.readString(pending).equals(journal.directory.getFileName().toString())) {
                        journal.state("REFUSED");Files.delete(pending);GitChangeJournal.forceDirectory(pending.getParent());completed=true;
                    }
                }catch(IOException|InterruptedException|RuntimeException uncertain){failure.addSuppressed(uncertain);}
                finally{if(wasInterrupted)Thread.currentThread().interrupt();}
            }
            if (!completed) try { journal.state(started ? "INTERRUPTED" : "REFUSED"); } catch (IOException secondary) { failure.addSuppressed(secondary); }
            if (failure instanceof InterruptedException) throw new InterruptedException(Objects.toString(failure.getMessage(), "Checkout stopped") + recovery);
            throw new IOException(Objects.toString(failure.getMessage(), "Checkout failed") + recovery, failure);
        } finally { if (acquired) Files.deleteIfExists(lock); }
    }

    static void requireSettled(Path git) throws IOException {
        Path pending = git.resolve("tuink/checkout-pending");
        if (Files.exists(pending, LinkOption.NOFOLLOW_LINKS)) throw GitReadContext.changed("A native checkout needs recovery before another write or a successful result check · Recovery: " + git.resolve("tuink/operations").toUri());
    }
    private static void archiveIndex(GitProcess process,GitReadContext read,GitChangeState.Index index,Path pack,long deadline,BooleanSupplier stop)throws IOException,InterruptedException {
        var ids=new TreeSet<String>();for(var id:index.blobs())ids.add(id.value());
        byte[] input=(String.join("\n",ids)+(ids.isEmpty()?"":"\n")).getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        var sizes=read.runInput(input,"cat-file","--batch-check=%(objectname) %(objecttype) %(objectsize)");GitChangeSandbox.require(sizes,"Cannot inspect recovery index objects");
        long total=0;int count=0;for(String line:GitReadContext.utf8(sizes.stdout()).lines().toList()){
            String[] fields=line.split(" ");if(fields.length!=3||!ids.contains(fields[0])||!fields[1].equals("blob"))throw GitReadContext.invalid("Index recovery needs available canonical blobs");
            try{long bytes=Long.parseLong(fields[2]);if(bytes<0||(total+=bytes)>MAX_BYTES)throw GitReadContext.invalid("Index recovery exceeds 512 MiB");}catch(NumberFormatException bad){throw GitReadContext.invalid("Invalid recovery object size");}count++;
        }if(count!=ids.size())throw GitReadContext.invalid("Incomplete index recovery objects");
        try(var output=Files.newOutputStream(pack,StandardOpenOption.CREATE_NEW)){
            GitChangeSandbox.require(process.runToInput(read.root(),List.of("--git-dir="+read.gitDirectory(),"--no-replace-objects","pack-objects","--stdout","--no-reuse-delta"),input,deadline,stop,output,MAX_BYTES),"Cannot archive recovery objects");
        }GitChangeJournal.forceFile(pack);
    }
    private static GitChangeState.FileEntry absent() { return new GitChangeState.FileEntry(new GitChangeState.FileIdentity(GitChangeState.Kind.ABSENT, null, 0, false, null), null); }
    private static Path path(Path root, GitPath name) throws IOException { return GitWorkingFiles.path(root,name); }
    private static Set<GitPath> files(Path root, GitReadContext read) throws IOException, InterruptedException {
        var result = new LinkedHashSet<GitPath>();
        try (var walk = Files.walk(root)) {
            var it = walk.iterator(); while (it.hasNext()) {
                read.check(); Path file = it.next();
                if (file.equals(root) || file.equals(root.resolve(".git")) || Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS)) continue;
                if (result.size() >= GitChangeState.MAX_PATHS) throw GitReadContext.invalid("Native checkout exceeds 10000 filesystem entries");
                result.add(relative(root, file));
            }
        }
        return result;
    }
    static GitPath relative(Path root, Path file) {
        String encoded = root.toUri().relativize(file.toUri()).toASCIIString();
        if (encoded.endsWith("/")) encoded = encoded.substring(0, encoded.length() - 1);
        var bytes = new ByteArrayOutputStream();
        for (int at = 0; at < encoded.length(); at++) if (encoded.charAt(at) == '%') { bytes.write(Integer.parseInt(encoded.substring(at + 1, at + 3), 16)); at += 2; } else bytes.write(encoded.charAt(at));
        return new GitPath(bytes.toByteArray());
    }
    private static Map<String, byte[]> metadata(GitReadContext read) throws IOException, InterruptedException {
        var result = new LinkedHashMap<String, byte[]>(); long total = 0;
        var roots = new LinkedHashSet<String>(GitMerge.METADATA); roots.addAll(List.of("HEAD", "logs/HEAD", "logs/refs", "packed-refs", "refs", "reftable", "rebase-merge", "rebase-apply", "sequencer"));
        var targets=new LinkedHashMap<String,Path>();
        for(String name:roots)targets.put(name,Path.of(GitReadContext.utf8(read.query(true,"rev-parse","--path-format=absolute","--git-path",name)).stripTrailing()));
        Path commonTable=Path.of(java.net.URI.create(read.location().commonDirectory())).resolve("reftable");
        if(!commonTable.equals(targets.get("reftable")))targets.put("common/reftable",commonTable);
        for (var item : targets.entrySet()) {
            String name=item.getKey();Path target=item.getValue();
            if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) { result.put(name, null); continue; }
            try (var walk = Files.walk(target)) {
                for (var file : walk.toList()) {
                    read.check(); if (Files.isSymbolicLink(file)) throw GitReadContext.invalid("Native recovery metadata cannot traverse symbolic links");
                    if (Files.isDirectory(file, LinkOption.NOFOLLOW_LINKS)) continue;
                    String key = name + (file.equals(target) ? "" : "/" + target.relativize(file));
                    byte[] bytes = GitLocalOperation.fileBytes(file, 32 * 1024 * 1024);
                    if ((total += bytes.length) > 64L * 1024 * 1024 || result.size() >= 10000) throw GitReadContext.invalid("Native recovery metadata exceeds its admission limit");
                    result.put(key, bytes);
                }
            }
        }
        return result;
    }
}
