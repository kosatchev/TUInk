package dev.tuink.tui;

import dev.tuink.core.DocumentCodec;
import dev.tuink.core.EditorEngine;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.project.git.GitPath;
import dev.tuink.project.git.RepositoryBranches;
import dev.tuink.project.git.RepositoryInspect;
import dev.tuink.project.git.RepositoryService;
import dev.tuink.project.git.RepositorySnapshot;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Reads one active Source view's committed baseline independently of interactive Git commands. */
final class GitGutterController implements AutoCloseable {
    private final DocumentIoController reads = new DocumentIoController();
    private final RepositoryService service;
    private final Runnable wakeup;
    private EditorEngine owner;
    private RepositorySnapshot snapshot;
    private Path path;
    private DocumentOpenMode openMode;
    private int diffKiB;
    private Request request;
    private DocumentIoController.Completion<Optional<List<String>>> completion;
    private boolean newPath;

    GitGutterController(RepositoryService service, Runnable wakeup) {
        this.service = service;
        this.wakeup = wakeup;
    }

    boolean ready() { return reads.ready(); }

    void update(EditorEngine engine, Path file, RepositorySnapshot repository, int diffKiB) {
        if (owner != engine) {
            if (owner != null) owner.setRepositoryGutterBaseline(false, null);
            owner = engine;
        }
        DocumentOpenMode openMode = openMode(engine);
        boolean statusChanged = repository != snapshot;
        if (statusChanged || !Objects.equals(path, file) || this.openMode != openMode || this.diffKiB != diffKiB) {
            Request next = request(file, repository, openMode, diffKiB);
            if (!Objects.equals(request, next) || next != null && statusChanged && completion != null && !completion.succeeded()) {
                reads.cancelRead();
                request = next;
                completion = null;
                if (next != null) reads.submit(() -> {
                    try { return read(next); }
                    finally { wakeup.run(); }
                }, result -> {
                    completion = result;
                    wakeup.run();
                });
            }
            snapshot = repository;
            path = file;
            this.openMode = openMode;
            this.diffKiB = diffKiB;
            newPath = next != null && next.path().equals(next.headPath()) && repository.entries().stream().anyMatch(entry -> entry.path().equals(next.path())
                && (entry.untracked() || entry.workTree() == RepositorySnapshot.Change.ADDED
                    || entry.index() == RepositorySnapshot.Change.ADDED));
        }
        reads.collect();
        if (owner == null) return;
        if (request == null) owner.setRepositoryGutterBaseline(false, null);
        else if (completion == null || !completion.succeeded()) owner.setRepositoryGutterBaseline(true, null);
        else if (completion.value().isPresent()) owner.setRepositoryGutterBaseline(true, completion.value().orElseThrow());
        else owner.setRepositoryGutterBaseline(newPath, newPath ? List.of() : null);
    }

    private static DocumentOpenMode openMode(EditorEngine engine) {
        if (engine == null) return DocumentOpenMode.DETECT;
        DocumentOpenMode mode = DocumentOpenMode.forMetadata(engine.model().fileMetadata());
        return switch (mode) {
            case WINDOWS_1251, CP866, KOI8_R -> mode;
            default -> DocumentOpenMode.DETECT;
        };
    }

    private static Request request(Path file, RepositorySnapshot repository, DocumentOpenMode openMode, int diffKiB) {
        if (file == null || repository == null) return null;
        Path root = Path.of(URI.create(repository.location().workTree()));
        if (!file.startsWith(root) || file.equals(root)) return null;
        String name = root.relativize(file).toString();
        byte[] encoded = name.getBytes(StandardCharsets.UTF_8);
        if (!root.resolve(new String(encoded, StandardCharsets.UTF_8)).equals(file)) return null;
        var path = new GitPath(encoded);
        var headPath = repository.entries().stream()
            .filter(entry -> entry.path().equals(path) && entry.originalPath() != null)
            .map(RepositorySnapshot.Entry::originalPath).findFirst().orElse(path);
        return new Request(new RepositoryBranches.Request(repository.location(), repository.head()), path, headPath, openMode, diffKiB);
    }

    private Optional<List<String>> read(Request request) throws IOException {
        var result = service.headFile(request.context(), request.headPath(), Thread.currentThread()::isInterrupted);
        if (result instanceof RepositoryInspect.NoHeadFile) return Optional.empty();
        if (result instanceof RepositoryInspect.Failure failure) throw new IOException(failure.message());
        byte[] bytes = ((RepositoryInspect.HeadBlob) result).bytes();
        var limits = new DocumentCodec.LoadLimits(request.diffKiB() * 1024, 32L * 1024 * 1024);
        var lines = DocumentCodec.read(new ByteArrayInputStream(bytes), request.mode(), limits, request.path().label()).lines();
        if (lines.stream().anyMatch(line -> line.indexOf('\0') >= 0)) throw new IOException("Binary Git baseline");
        return Optional.of(lines);
    }

    @Override public void close() { reads.close(0); }

    private record Request(RepositoryBranches.Request context, GitPath path, GitPath headPath, DocumentOpenMode mode, int diffKiB) {}
}
