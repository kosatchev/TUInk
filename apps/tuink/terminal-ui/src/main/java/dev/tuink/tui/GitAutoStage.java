package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
import dev.tuink.editor.session.document.DocumentIoCoordinator;
import dev.tuink.project.git.RepositoryService;
import dev.tuink.project.git.RepositoryStage;
import dev.tuink.storage.jvm.FileBaseline;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.PosixFilePermission;
import java.util.Set;
import java.util.concurrent.Callable;

/** Couples one explicit save and its optional index update on the file I/O worker. */
record GitAutoStage(RepositoryService service, Set<String> repositories, FileBaseline previous) {
    record Save(DocumentIoCoordinator.Completion completion, RepositoryStage.AutoStageResult stage) {
        SaveWorkflow.Notice notice(SaveWorkflow.Notice saved) {
            return switch (stage) {
                case RepositoryStage.AutoStaged ignored -> SaveWorkflow.Notice.success(UiSymbols.label("Saved · Staged"));
                case RepositoryStage.AutoStageFailed failed -> SaveWorkflow.Notice.warning(UiSymbols.label("Saved · ") + failed.message());
                case RepositoryStage.AutoStageSkipped ignored -> saved;
                case null -> saved;
            };
        }
    }

    static Save perform(GitAutoStage autoStage, Callable<DocumentIoCoordinator.Completion> save) throws Exception {
        if (autoStage == null) return new Save(save.call(), null);
        var previous = autoStage.previousContent();
        var completed = save.call();
        var receipt = completed.receipt();
        if (receipt == null || !(receipt.baseline() instanceof FileBaseline saved)
                || !saved.target().equals(autoStage.previous.target()))
            return new Save(completed, null);
        try {
            var stage = autoStage.service.stageAfterSave(autoStage.repositories, saved.target().toUri().toString(),
                saved.sha256(), saved.byteSize(), previous == null ? null : previous.bytes(),
                previous != null && previous.executable(), () -> Thread.currentThread().isInterrupted());
            return new Save(completed, stage);
        } catch (RuntimeException failure) {
            // The file has already been published. Preserve its receipt even if the optional Git provider fails.
            return new Save(completed, new RepositoryStage.AutoStageFailed("Git auto-stage failed"));
        }
    }

    private record PreviousContent(byte[] bytes, boolean executable) {}

    private PreviousContent previousContent() {
        Path path = previous.target();
        try {
            if (previous.byteSize() > RepositoryStage.MAX_SAVED_BYTES
                    || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) return null;
            try (var input = Files.newInputStream(path, LinkOption.NOFOLLOW_LINKS)) {
                byte[] bytes = input.readNBytes(RepositoryStage.MAX_SAVED_BYTES + 1);
                if (bytes.length > RepositoryStage.MAX_SAVED_BYTES
                        || !previous.sha256().equals(FileBaseline.fromBytes(path, bytes).sha256())) return null;
                boolean executable = Files.getFileStore(path).supportsFileAttributeView("posix")
                    ? Files.getPosixFilePermissions(path, LinkOption.NOFOLLOW_LINKS).contains(PosixFilePermission.OWNER_EXECUTE)
                    : Files.isExecutable(path);
                return new PreviousContent(bytes, executable);
            }
        } catch (IOException | SecurityException unavailable) {
            return null;
        }
    }
}
