package dev.tuink.project.git.jvm;

import dev.tuink.project.git.RepositoryService;
import dev.tuink.project.git.GitPath;
import dev.tuink.project.git.RepositoryStage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.function.Supplier;

/** A fresh read with its own deadline and cancellation rights, even after Stop. */
final class GitStageState {
    static RepositoryStage.State read(GitProcess process, long timeout, RepositoryStage.Request request,
            String desiredIndex, Supplier<RepositoryService.Result> refresh) {
        try {
            var value = refresh.get();
            if (!(value instanceof RepositoryService.Ready ready)
                    || !ready.snapshot().location().equals(request.comparison().location()))
                return RepositoryStage.State.unknown("Cannot verify the original repository; check the result before retrying");
            var read = new GitReadContext(process, timeout, request.comparison().location(), () -> false);
            GitNativeCheckout.requireSettled(read.gitDirectory());
            read.verify(ready.snapshot().head());
            var originalPath = request.action() == RepositoryStage.Action.UNSTAGE
                && request.comparison().entry().index() == dev.tuink.project.git.RepositorySnapshot.Change.RENAMED ? request.comparison().entry().originalPath() : null;
            String entry = entry(read, request.comparison().entry().path());
            String original = originalPath == null ? "" : entry(read, originalPath);
            read.verify(ready.snapshot().head());
            if (!entry.equals(entry(read, request.comparison().entry().path())) || originalPath != null && !original.equals(entry(read, originalPath)))
                return RepositoryStage.State.unknown("Index changed during verification; check the result again");
            var outcome = !desiredIndex.isEmpty() && (desiredIndex.equals("-") ? entry.isEmpty() : desiredIndex.equals(entry)) ? RepositoryStage.Outcome.APPLIED
                : request.version().index().equals(entry) ? RepositoryStage.Outcome.UNCHANGED : RepositoryStage.Outcome.CHANGED;
            String notice = "";
            if (originalPath != null && (outcome == RepositoryStage.Outcome.APPLIED
                    && !original.equals(GitStage.headEntry(read, request.head().objectId(), originalPath))
                || outcome == RepositoryStage.Outcome.UNCHANGED && !original.isEmpty())) {
                outcome = RepositoryStage.Outcome.CHANGED; notice = "Renamed source index entry changed; review Git Changes";
            }
            return new RepositoryStage.State(outcome, ready.snapshot(), entry, notice);
        } catch (IOException | IllegalArgumentException | SecurityException failure) {
            return RepositoryStage.State.unknown("Cannot verify the index; check the result before retrying");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return RepositoryStage.State.unknown("Index verification was interrupted; check the result before retrying");
        }
    }
    static String entry(GitReadContext read, GitPath path) throws IOException, InterruptedException {
        String name = path.utf8().orElseThrow(() -> GitReadContext.invalid("Unsupported Git path"));
        byte[] bytes = read.query(true, "ls-files", "--stage", "-z", "--", name);
        if (bytes.length == 0) return "";
        int tab = -1;
        for (int i = 0; i < bytes.length; i++) if (bytes[i] == '\t') { tab = i; break; }
        if (tab < 0 || bytes[bytes.length - 1] != 0
                || !Arrays.equals(Arrays.copyOfRange(bytes, tab + 1, bytes.length - 1), path.bytes()))
            return "unmerged";
        String token = new String(bytes, 0, tab, StandardCharsets.US_ASCII);
        if (!token.matches("[0-7]{6} (?:[0-9a-f]{40}|[0-9a-f]{64}) 0")) return "unmerged";
        return token;
    }
}
