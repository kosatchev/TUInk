package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.TextInput;
import dev.tuink.project.git.RepositoryStage;
import dev.tuink.tui.command.TuinkCommand;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs({OS.LINUX, OS.MAC})
class GitOperationIntegrationTest {
    @TempDir Path directory;
    private Path repo, metadata, ready, release;

    @Test void diagnosticsDetailsAndStopKeepTheEditorResponsiveAndUndoIntact() throws Exception {
        try (var window = fixture(false)) {
            var source = window.active(); start(window); var before = source.tabSession().model().snapshotLines();
            byte[] index = Files.readAllBytes(metadata.resolve("index")); String head = git(repo, "rev-parse", "HEAD");
            window.event(new TextInput("more "));
            assertNotEquals(before, source.tabSession().model().snapshotLines(), "Typing remains available while Git is running");
            operation(window, TuinkCommand.GIT_OPERATION_DETAILS);
            var details = assertInstanceOf(GitOperationTab.class, window.selected());
            assertTrue(details.snapshot.stderrBytes() > 64000);
            assertTrue(String.join("\n", details.snapshot.lines()).contains("DIAGNOSTICS_READY"));
            details.commands().copy().execute(PresentationCommands.CopyAction.SELECT_ALL);
            assertTrue(details.copiedText().contains("DIAGNOSTICS_READY"));
            int rows = details.rowCount();
            window.command(TuinkCommand.SEARCH_OPEN); window.event(new TextInput("DIAGNOSTICS_READY"));
            assertEquals("DIAGNOSTICS_READY", details.query.text());
            operation(window, TuinkCommand.GIT_OPERATION_STOP);
            window.await(() -> !window.ui.gitOperation.busy());
            assertTrue(window.ui.gitOperation.message().contains("Stopped"));
            assertArrayEquals(index, Files.readAllBytes(metadata.resolve("index")));
            assertEquals(head, git(repo, "rev-parse", "HEAD")); assertEquals("working\n", Files.readString(window.document));
            assertEquals(rows, details.rowCount(), "Background output does not replace the selected log snapshot");
            window.command(TuinkCommand.GIT_REFRESH);
            var checked = assertInstanceOf(GitOperationTab.class, window.selected()); assertNotSame(details, checked);
            assertEquals(RepositoryStage.Outcome.UNCHANGED, checked.snapshot.execution().state().outcome());
            window.command(TuinkCommand.TAB_CLOSE); assertSame(source, window.selected());
            var text = source.tabSession().model().snapshotLines(); window.command(TuinkCommand.EDIT_UNDO);
            assertNotEquals(text, source.tabSession().model().snapshotLines());
        }
    }

    @Test void aLateCompletionInAnotherWorkingFolderDoesNotPublishAViewOrResultNotice() throws Exception {
        try (var window = fixture(false)) {
            var source = window.active(); start(window); var text = source.tabSession().model().snapshotLines();
            long revision = source.tabSession().model().revision(); int views = window.context.presentations().size();
            Path other = Files.createDirectory(directory.resolve("other")); git(other, "init", "-b", "other");
            Files.writeString(other.resolve("other.txt"), "other\n"); git(other, "add", "."); git(other, "commit", "-m", "other");
            byte[] otherIndex = Files.readAllBytes(other.resolve(".git/index"));
            window.controller.openFolder(other); window.frame(); Files.writeString(release, "go");
            window.await(() -> !window.ui.gitWriteBusy);
            assertFalse(window.ui.gitOperation.available()); assertSame(source, window.selected());
            assertEquals(views, window.context.presentations().size()); assertEquals(text, source.tabSession().model().snapshotLines());
            assertEquals(revision, source.tabSession().model().revision());
            assertFalse(message(window).contains("Staged saved version"));
            assertArrayEquals(otherIndex, Files.readAllBytes(other.resolve(".git/index")));
            assertEquals("working\n", git(repo, "show", ":file.txt"));
        }
    }

    @Test void unavailableRepositoryKeepsCheckResultReachableUntilTheStateIsEstablished() throws Exception {
        try (var window = fixture(true)) {
            start(window); byte[] pointer = Files.readAllBytes(repo.resolve(".git"));
            byte[] index = Files.readAllBytes(metadata.resolve("index"));
            Files.writeString(repo.resolve(".git"), "gitdir: " + directory.resolve("missing-admin") + "\n");
            operation(window, TuinkCommand.GIT_OPERATION_STOP);
            window.await(() -> !window.ui.gitOperation.busy() && window.ui.gitOperation.canCheck());
            assertTrue(window.ui.gitWriteBusy, "An unknown result blocks another write in the same context");
            assertFalse(window.ui.gitOperation.canStop());
            window.command(TuinkCommand.GIT_REFRESH);
            window.await(() -> !window.ui.gitAvailable);
            assertTrue(window.ui.gitOperation.available(), "Current operation stays available without successful discovery");
            Files.write(repo.resolve(".git"), pointer);
            operation(window, TuinkCommand.GIT_OPERATION_CHECK);
            window.await(() -> !window.ui.gitOperation.busy() && !window.ui.gitOperation.canCheck());
            window.await(() -> window.ui.gitAvailable);
            assertFalse(window.ui.gitWriteBusy); assertTrue(window.ui.gitOperation.message().contains("unchanged"));
            assertArrayEquals(index, Files.readAllBytes(metadata.resolve("index")));
        }
    }

    @Test void closingTheWindowStopsTheChildAndDoesNotPublishALateReceipt() throws Exception {
        try (var window = fixture(false)) {
            start(window); var source = window.active(); var text = source.tabSession().model().snapshotLines();
            int views = window.context.presentations().size(); byte[] index = Files.readAllBytes(metadata.resolve("index"));
            window.controller.closeDocumentIo();
            assertEquals(views, window.context.presentations().size()); assertEquals(text, source.tabSession().model().snapshotLines());
            assertArrayEquals(index, Files.readAllBytes(metadata.resolve("index"))); assertFalse(Files.exists(metadata.resolve("index.lock")));
        }
    }

    @Test void singleFileCapabilitiesRetainProgressAndReceiveTheWriteRefreshInManualMode() throws Exception {
        try (var window = fixture(false)) {
            window.ui.gitPreferences = dev.tuink.tui.flow.GitPreferences.defaults().with("refresh", 0);
            var source = window.active(); start(window, false); assertNull(window.ui.project.root());
            var text = source.tabSession().model().snapshotLines(); long revision = source.tabSession().model().revision();
            window.command(TuinkCommand.SETTINGS_GIT_CAPABILITIES); window.await(() -> window.selected() instanceof GitCapabilitiesTab);
            var report = (GitCapabilitiesTab) window.selected();
            assertEquals(repo.toUri().toString(), report.repositoryLocation.workTree());
            assertTrue(window.ui.gitOperation.available()); assertTrue(window.ui.gitOperation.canStop());
            Files.writeString(release, "go");
            window.await(() -> !window.ui.gitWriteBusy && window.ui.sidebar.git.rows().contains("▾ Staged (1)")
                && window.ui.sidebar.git.rows().stream().noneMatch(row -> row.startsWith("Refreshing")));
            assertSame(report, window.selected()); assertTrue(window.ui.gitOperation.available());
            assertEquals("working\n", git(repo, "show", ":file.txt")); assertEquals("working\n", Files.readString(window.document));
            assertEquals(text, source.tabSession().model().snapshotLines()); assertEquals(revision, source.tabSession().model().revision());
            window.command(TuinkCommand.TAB_CLOSE); window.command(TuinkCommand.EDIT_UNDO);
            assertEquals(List.of("base", ""), source.tabSession().model().snapshotLines());
        } finally { if (release != null) Files.writeString(release, "go"); }
    }
    private EditorWindowFixture fixture(boolean separate) throws Exception {
        repo = Files.createDirectory(directory.resolve("repo")); metadata = separate ? directory.resolve("admin") : repo.resolve(".git");
        var window = new EditorWindowFixture(repo, "file.txt", false, List.of("base", ""));
        if (separate) git(repo, "init", "-b", "main", "--separate-git-dir=" + metadata);
        else git(repo, "init", "-b", "main");
        git(repo, "config", "core.autocrlf", "false"); git(repo, "config", "core.hooksPath", directory.resolve("no-hooks").toString());
        Files.writeString(repo.resolve(".gitattributes"), "file.txt filter=controlled\n");
        git(repo, "add", "."); git(repo, "commit", "-m", "base");
        ready = directory.resolve("filter-ready"); release = directory.resolve("filter-release");
        Path script = directory.resolve("filter.sh");
        Files.writeString(script, "#!/bin/sh\nif test \"$GIT_OPTIONAL_LOCKS\" = 1; then\n"
            + "i=0; while test $i -lt 10000; do printf 'diagnostic-line-%s\\n' \"$i\" >&2; i=$((i+1)); done\n"
            + "printf 'DIAGNOSTICS_READY\\n' >&2\n: > " + quote(ready) + "\n"
            + "while test ! -f " + quote(release) + "; do sleep 0.01; done\nprintf 'OPERATION_FINISHED\\n' >&2\nfi\ncat\n");
        assertTrue(script.toFile().setExecutable(true)); git(repo, "config", "filter.controlled.clean", quote(script));
        Files.writeString(window.document, "working\n"); return window;
    }
    private void start(EditorWindowFixture window) throws Exception { start(window, true); }
    private void start(EditorWindowFixture window, boolean folder) throws Exception {
        window.resize(42, 120); window.event(new TextInput("draft "));
        if (folder) window.controller.openFolder(repo);
        else {
            window.command(TuinkCommand.GIT_REFRESH);
            window.await(() -> window.ui.gitAvailable);
        }
        window.command(TuinkCommand.GIT_OPEN);
        window.await(() -> window.ui.sidebar.git.selection() != null && window.ui.sidebar.git.rows().contains("▾ Unstaged (1)")
            && window.ui.sidebar.git.rows().stream().noneMatch(row -> row.startsWith("Refreshing")));
        if (folder) window.command(TuinkCommand.UI_ESCAPE);
        window.event(KeyStroke.of(KeyStroke.Key.F8)); window.openMenuSubmenu(GitSelectionActions.MENU_KEY);
        window.await(() -> window.ui.gitSelection.stageEnabled());
        window.selectMenuCommand(TuinkCommand.GIT_STAGE_SAVED); window.event(KeyStroke.of(KeyStroke.Key.ENTER));
        window.await(() -> Files.exists(ready) && window.ui.gitOperation.canStop());
    }
    private static void operation(EditorWindowFixture window, TuinkCommand command) throws Exception {
        window.event(KeyStroke.of(KeyStroke.Key.F8)); window.openMenuSubmenu("git-operation");
        window.selectMenuCommand(command); window.event(KeyStroke.of(KeyStroke.Key.ENTER));
    }
    private static String message(EditorWindowFixture window) { return window.selected().uiState().notification == null ? "" : window.selected().uiState().notification.message; }
    private String git(Path folder, String... arguments) throws Exception {
        var args = new ArrayList<>(List.of("git", "--no-optional-locks", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
            "-c", "commit.gpgsign=false", "-c", "core.hooksPath=" + directory.resolve("no-hooks")));
        args.addAll(List.of(arguments)); var builder = new ProcessBuilder(args).directory(folder.toFile()).redirectErrorStream(true);
        builder.environment().keySet().removeIf(key -> key.startsWith("GIT_"));
        builder.environment().put("GIT_CONFIG_NOSYSTEM", "1"); builder.environment().put("GIT_CONFIG_GLOBAL", directory.resolve("no-global").toString());
        var process = builder.start(); var output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(process.waitFor(10, TimeUnit.SECONDS)); assertEquals(0, process.exitValue(), output); return output;
    }
    private static String quote(Path path) { return "'" + path.toString().replace("'", "'\\''") + "'"; }
}
