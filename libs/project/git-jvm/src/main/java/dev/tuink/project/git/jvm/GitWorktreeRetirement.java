package dev.tuink.project.git.jvm;

import java.io.IOException;
import java.net.URI;
import java.nio.file.*;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.*;
import dev.tuink.project.git.RepositoryOperation;

/** Unregistration retires whole physical stores. Neither submodule history nor unknown metadata is deleted. */
final class GitWorktreeRetirement {
    private GitWorktreeRetirement() {}

    static final class Registration {
        final Path administration;
        private final Object key;
        private final byte[] pointer;
        private Registration(GitReadContext owner, Path administration) throws IOException {
            Path records = Path.of(URI.create(owner.location().commonDirectory())).resolve("worktrees");
            if (!administration.getParent().equals(records) || !records.toRealPath().equals(records)
                || administration.equals(owner.gitDirectory()) || !Files.isDirectory(administration, LinkOption.NOFOLLOW_LINKS))
                throw GitReadContext.invalid("Selected administration is not an independent linked-worktree record");
            this.administration = administration;
            key = Files.readAttributes(administration, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).fileKey();
            Path gitdir = administration.resolve("gitdir");
            pointer = Files.exists(gitdir,LinkOption.NOFOLLOW_LINKS) ? GitLocalOperation.fileBytes(gitdir,65536) : null;
            requireCurrent();
        }
        void requireCurrent() throws IOException {
            if (!Files.isDirectory(administration, LinkOption.NOFOLLOW_LINKS)
                || !Objects.equals(key, Files.readAttributes(administration, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS).fileKey()))
                throw GitReadContext.changed("Worktree administration changed before retirement");
            Path gitdir = administration.resolve("gitdir");
            byte[] current = Files.exists(gitdir,LinkOption.NOFOLLOW_LINKS) ? GitLocalOperation.fileBytes(gitdir,65536) : null;
            if (!Arrays.equals(pointer,current)) throw GitReadContext.changed("Worktree administration binding changed before retirement");
            for (String name : List.of("locked", "index.lock", "HEAD.lock"))
                if (Files.exists(administration.resolve(name), LinkOption.NOFOLLOW_LINKS))
                    throw GitReadContext.changed("Worktree administration is locked; wait before retirement");
        }
        void requireFilesystem(Path destination) throws IOException {
            if (!Files.getFileStore(administration).equals(Files.getFileStore(administration.getParent()))
                || !Files.getFileStore(administration.getParent()).equals(Files.getFileStore(destination)))
                throw GitReadContext.invalid("Worktree administration needs an atomic recovery move on the same filesystem");
        }
        void preserve(Path destination) throws IOException {
            requireCurrent();
            Files.move(administration, destination, StandardCopyOption.ATOMIC_MOVE);
            GitChangeJournal.forceDirectory(administration.getParent());
            GitChangeJournal.forceDirectory(destination.getParent());
        }
    }

    static Registration linked(GitReadContext owner, GitReadContext selected) throws IOException, InterruptedException {
        if (!owner.location().commonDirectory().equals(selected.location().commonDirectory()))
            throw GitReadContext.invalid("Selected worktree belongs to another repository");
        var registration = new Registration(owner, selected.gitDirectory());
        Path pointer = selected.gitDirectory().resolve("gitdir");
        String text = GitReadContext.utf8(GitLocalOperation.fileBytes(pointer, 65536)).replaceFirst("\n$", "");
        Path recorded = Path.of(text);
        if (!recorded.isAbsolute()) recorded = selected.gitDirectory().resolve(recorded);
        if (!recorded.normalize().equals(selected.root().resolve(".git")))
            throw GitReadContext.changed("Selected folder and worktree administration do not point to each other");
        selected.verifyLocation();
        return registration;
    }

    static List<Registration> pruning(GitReadContext owner, String preview) throws IOException {
        if (preview.isBlank()) return List.of();
        Path records = Path.of(URI.create(owner.location().commonDirectory())).resolve("worktrees");
        var available = new ArrayList<Path>();
        if (Files.isDirectory(records, LinkOption.NOFOLLOW_LINKS)) try (var list = Files.list(records)) {
            var iterator = list.iterator();
            while (iterator.hasNext()) {
                if (available.size() >= 5000) throw GitReadContext.invalid("Worktree retirement exceeds 5000 records");
                available.add(iterator.next());
            }
        }
        var selected = new LinkedHashSet<Path>();
        for (String line : preview.lines().filter(value -> !value.isBlank()).toList()) {
            var matches = available.stream().filter(path -> line.startsWith("Removing worktrees/" + path.getFileName() + ": ")).toList();
            if (matches.size() != 1) throw GitReadContext.invalid("Cannot establish exact native worktree-prune targets; records were kept");
            selected.add(matches.getFirst());
        }
        var result = new ArrayList<Registration>();
        for (Path path : selected) result.add(new Registration(owner, path));
        return List.copyOf(result);
    }

    static void remove(GitReadContext owner, GitReadContext selected, GitChangeJournal journal,
                       GitChangeExecutor.Revalidate validate, RepositoryOperation.Monitor monitor) throws IOException, InterruptedException {
        var registration = linked(owner, selected);
        registration.requireFilesystem(journal.directory);
        Path source = selected.root();
        if (!Files.getFileStore(source).equals(Files.getFileStore(source.getParent()))
            || !Files.getFileStore(source.getParent()).equals(Files.getFileStore(journal.directory)))
            throw GitReadContext.invalid("Worktree removal needs an atomic recovery move on the same filesystem");
        Path worktree = journal.directory.resolve("preserved-worktree"), administration = journal.directory.resolve("preserved-administration");
        journal.directories(Map.of(source, worktree, registration.administration, administration));
        validate.run(); registration.requireCurrent(); journal.state("RETIRING");
        retire(journal, () -> {
            Files.move(source, worktree, StandardCopyOption.ATOMIC_MOVE);
            GitChangeJournal.forceDirectory(source.getParent()); GitChangeJournal.forceDirectory(journal.directory);
            // Writes through an already-open worktree or child gitdir descriptor remain in these physical stores.
            monitor.phase(RepositoryOperation.Phase.PUBLISHING);
            registration.preserve(administration);
        });
    }

    static void prune(GitReadContext owner, List<Registration> records, GitChangeJournal journal,
                      GitChangeExecutor.Revalidate validate, RepositoryOperation.Monitor monitor) throws IOException, InterruptedException {
        var destinations = new LinkedHashMap<Path, Path>();
        for (int index = 0; index < records.size(); index++) {
            var record = records.get(index); record.requireFilesystem(journal.directory);
            destinations.put(record.administration, journal.directory.resolve("preserved-administration-" + index));
        }
        journal.directories(destinations); validate.run(); journal.state("RETIRING");
        retire(journal, () -> {
            monitor.phase(RepositoryOperation.Phase.PUBLISHING);
            for (var record : records) { owner.check(); record.preserve(destinations.get(record.administration)); }
        });
    }

    private static void retire(GitChangeJournal journal, GitChangeExecutor.Revalidate mutation) throws IOException, InterruptedException {
        try { mutation.run(); journal.state("COMPLETED"); }
        catch (IOException | InterruptedException | RuntimeException failure) {
            try { journal.state("INTERRUPTED"); } catch (IOException secondary) { failure.addSuppressed(secondary); }
            throw failure;
        }
    }
}
