package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.TextInput;
import dev.tuink.editor.command.CommandInvocation;
import dev.tuink.project.git.RepositoryComparison;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuink.tui.flow.GitPreferences;
import dev.tuink.tui.flow.PalettePreferences;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class GitFoundationIntegrationTest {
    @TempDir Path root;

    @ParameterizedTest @EnumSource(PalettePreferences.Layout.class)
    void stageRefreshesAllViewsPreservesSelectionAndKeepsSourceBaselinesAndUndo(PalettePreferences.Layout layout) throws Exception {
        try (var window = new EditorWindowFixture(root, "file-20.txt", false, List.of("base", ""))) {
            git("init", "-b", "main"); git("config", "core.hooksPath", root.resolve("no-hooks").toString());
            for (int i = 0; i < 40; i++) Files.writeString(root.resolve("file-%02d.txt".formatted(i)), "base\n");
            git("add", "."); git("commit", "-m", "BASE");
            for (int i = 0; i < 40; i++) Files.writeString(root.resolve("file-%02d.txt".formatted(i)), "saved " + i + "\n");
            window.event(new TextInput("draft "));
            var source = window.active(); var document = source.documentSession().document();
            var binding = document.binding(); var text = source.tabSession().model().snapshotLines(); long revision = source.tabSession().model().revision();
            String head = git("rev-parse", "HEAD");
            window.ui.gitPreferences = GitPreferences.defaults().with("refresh", 0);
            window.resize(26, 120); window.controller.openFolder(root);
            window.command(switch (layout) {
                case SINGLE -> TuinkCommand.VIEW_PALETTES_SINGLE;
                case EQUAL -> TuinkCommand.VIEW_PALETTES_EQUAL;
                case CUSTOM -> TuinkCommand.VIEW_PALETTES_CUSTOM;
            });
            window.command(TuinkCommand.GIT_OPEN); var sidebar = window.ui.sidebar;
            window.await(() -> sidebar.git.rows().contains("▾ Unstaged (40)") && sidebar.git.rows().stream().noneMatch(row -> row.startsWith("Refreshing")));
            for (int i = 0; i < 50 && !selectedFile(window, "file-20.txt"); i++) window.event(KeyStroke.of(KeyStroke.Key.ARROW_DOWN));
            assertTrue(selectedFile(window, "file-20.txt")); assertTrue(sidebar.git.firstVisible() > 0);
            window.event(KeyStroke.of(KeyStroke.Key.ENTER)); window.await(() -> window.selected() instanceof DiffTab);
            var previous = (DiffTab) window.selected(); assertTrue(previous.contextCurrent);
            window.command(TuinkCommand.GIT_OPEN); window.await(() -> selectedFile(window, "file-20.txt") && sidebar.git.rows().stream().noneMatch(row -> row.startsWith("Refreshing")));
            var preferences = sidebar.preferences();
            window.event(KeyStroke.of(KeyStroke.Key.F8)); window.openMenuSubmenu(GitSelectionActions.MENU_KEY);
            window.await(() -> window.ui.gitSelection.stageEnabled()); window.selectMenuCommand(TuinkCommand.GIT_STAGE_SAVED);
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(() -> !window.ui.gitWriteBusy && sidebar.git.rows().contains("▾ Staged (1)") && selectedFile(window, "file-20.txt")
                && sidebar.git.selection().request().kind() == RepositoryComparison.Kind.STAGED
                && sidebar.git.rows().stream().noneMatch(row -> row.startsWith("Refreshing")));
            assertEquals(layout, sidebar.layout()); assertEquals(preferences, sidebar.preferences());
            assertTrue(sidebar.git.firstVisible() < 6, "The selected staged file remains visible");
            assertFalse(previous.contextCurrent, "The earlier saved Diff keeps its text but loses its current-input claim");
            assertEquals("saved 20\n", git("show", ":file-20.txt")); assertEquals("base\n", git("show", ":file-21.txt"));
            assertEquals(head, git("rev-parse", "HEAD")); assertEquals("saved 20\n", Files.readString(window.document));
            assertEquals(binding.version(), document.binding().version());
            assertEquals(binding.resource().id(), document.binding().resource().id()); assertEquals(text, source.tabSession().model().snapshotLines());
            assertEquals(revision, source.tabSession().model().revision()); assertTrue(source.state().isDirty());
            assertEquals(root, sidebar.tree.root());
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE)); window.command(TuinkCommand.TAB_CLOSE);
            assertSame(source, window.selected()); window.command(TuinkCommand.EDIT_UNDO);
            assertEquals(List.of("base", ""), source.tabSession().model().snapshotLines());
        }
    }
    @Test void gitSettingsApplyThroughCommandsAndCapabilitiesUseTheSharedReadableView() throws Exception {
        try (var window = new EditorWindowFixture(root, false, List.of("original"))) {
            var source = window.active(); window.event(new TextInput("draft "));
            preference(window, TuinkCommand.SETTINGS_GIT_REFRESH, "0");
            preference(window, TuinkCommand.SETTINGS_GIT_ENTRIES, "1000");
            preference(window, TuinkCommand.SETTINGS_GIT_HISTORY, "2000");
            preference(window, TuinkCommand.SETTINGS_GIT_DIFF, "256");
            preference(window, TuinkCommand.SETTINGS_GIT_LOG, "4");
            var expected = new GitPreferences(0, 1000, 2000, 256, 4);
            assertEquals(expected, window.ui.settingsSnapshot(window.host.theme).git());
            preference(window, TuinkCommand.SETTINGS_GIT_DIFF, "7"); assertEquals(expected, window.ui.gitPreferences);
            window.command(TuinkCommand.SETTINGS_TOGGLE_AUTO_INDENT);
            assertEquals(expected, window.settingsSession.preferences(window.ui.settingsSnapshot(window.host.theme)).git());
            window.command(TuinkCommand.SETTINGS_GIT_CAPABILITIES); window.await(() -> window.selected() instanceof GitCapabilitiesTab);
            var report = (GitCapabilitiesTab) window.selected();
            report.commands().copy().execute(PresentationCommands.CopyAction.SELECT_ALL);
            assertTrue(report.copiedText().contains("git version ")); assertTrue(report.copiedText().contains("Stage/Unstage"));
            assertTrue(report.copiedText().contains("Local branches, tracking/upstream, Switch and local tags"));
            window.command(TuinkCommand.SEARCH_OPEN); window.event(new TextInput("post-index-change"));
            assertEquals("post-index-change", report.query.text());
            window.command(TuinkCommand.TAB_CLOSE); assertSame(source, window.selected());
            window.command(TuinkCommand.EDIT_UNDO); assertEquals("original", source.tabSession().model().getLine(0));
        }
    }
    @Test void manualRefreshIsReachableFromSettingsBeforeARepositoryHasBeenDetected() throws Exception {
        try (var window = new EditorWindowFixture(root, false, List.of("source"))) {
            preference(window, TuinkCommand.SETTINGS_GIT_REFRESH, "0");
            window.await(() -> window.ui.sidebar.git.rows().contains("No Git repository in this folder"));
            assertFalse(window.ui.gitAvailable);
            git("init", "-b", "main");
            window.event(KeyStroke.of(KeyStroke.Key.F5)); window.selectMenuCommand(TuinkCommand.GIT_REFRESH);
            window.event(KeyStroke.of(KeyStroke.Key.ENTER)); window.await(() -> window.ui.gitAvailable);
            assertEquals("source", window.active().tabSession().model().getLine(0));
        }
    }
    private static boolean selectedFile(EditorWindowFixture window, String file) {
        var selected = window.ui.sidebar.git.selection(); return selected != null && selected.request().entry().path().label().equals(file);
    }
    private static void preference(EditorWindowFixture window, TuinkCommand command, String value) {
        var key = KeyStroke.of(KeyStroke.Key.F12); window.keymap.rebind(key, new CommandInvocation(command.id(), Map.of("value", value))); window.event(key);
    }
    private String git(String... args) throws Exception {
        var command = new ArrayList<>(List.of("git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
            "-c", "commit.gpgsign=false", "-c", "core.hooksPath=" + root.resolve("no-hooks")));
        command.addAll(List.of(args)); var builder = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true);
        builder.environment().keySet().removeIf(key -> key.startsWith("GIT_"));
        builder.environment().put("GIT_CONFIG_NOSYSTEM", "1"); builder.environment().put("GIT_CONFIG_GLOBAL", root.resolve("no-global-config").toString());
        var process = builder.start(); process.getOutputStream().close(); String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(process.waitFor(10, TimeUnit.SECONDS)); assertEquals(0, process.exitValue(), output); return output;
    }
}
