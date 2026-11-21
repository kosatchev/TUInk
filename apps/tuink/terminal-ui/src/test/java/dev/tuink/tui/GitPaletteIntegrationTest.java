package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.PasteEvent;
import dev.tuiframe.input.TextInput;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitPaletteIntegrationTest {
    @TempDir Path directory;
    @Test void gitIsAnIndependentThirdPaletteAndItsInputCannotEditTheDocument() throws Exception {
        try (var window = new EditorWindowFixture(directory, "document.txt", false, List.of("original"))) {
            window.event(new TextInput("buffer "));
            git(directory, "init", "-b", "main"); git(directory, "add", "document.txt"); git(directory, "commit", "-m", "initial");
            Files.writeString(directory.resolve("document.txt"), "on disk"); git(directory, "add", "document.txt");
            Files.writeString(directory.resolve("document.txt"), "disk after index");
            window.controller.openFolder(directory);
            var source = window.active();
            window.event(KeyStroke.of(KeyStroke.Key.G, KeyStroke.Modifier.ALT));
            window.await(() -> window.ui.sidebar.git.rows().contains("Staged (1)") && window.ui.sidebar.git.rows().contains("Unstaged (1)"));
            assertEquals(List.of(SidebarState.Content.FOLDERS, SidebarState.Content.SEARCH, SidebarState.Content.GIT), window.ui.sidebar.order());
            assertEquals(SidebarState.Content.GIT, window.ui.sidebar.content);
            assertNotNull(window.ui.sidebar.placement.git());
            assertTrue(window.ui.sidebar.git.rows().contains("Unsaved buffers: 1 · separate from disk"));
            String original = source.tabSession().model().getLine(0);
            long revision = source.tabSession().model().revision();
            window.event(new TextInput("not a document edit")); window.event(new PasteEvent("not a paste", false));
            window.command(TuinkCommand.EDIT_UNDO); window.command(TuinkCommand.EDIT_PASTE);
            assertEquals(original, source.tabSession().model().getLine(0)); assertEquals(revision, source.tabSession().model().revision());
            assertEquals("disk after index", Files.readString(directory.resolve("document.txt")));
            window.ui.sidebar.notesMode(true); window.frame();
            assertTrue(window.ui.sidebar.order().contains(SidebarState.Content.GIT));
            window.ui.sidebar.activate(SidebarState.Content.GIT); window.frame();
            assertNotNull(window.ui.sidebar.placement.git());
            window.ui.sidebar.notesMode(false); window.frame();
            window.ui.sidebar.activate(SidebarState.Content.GIT); window.frame();
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE)); assertFalse(window.ui.sidebar.focused);
        }
    }
    @Test void threePaletteHeadersHaveCompleteKeyboardOrderAndIndependentHeightDividers() throws Exception {
        try (var window = new EditorWindowFixture(directory, "document.txt", false, List.of("text"))) {
            window.controller.openFolder(directory); window.command(TuinkCommand.GIT_OPEN);
            var dock = window.ui.sidebar;
            dock.activate(SidebarState.Content.FOLDERS); dock.headerFocused = true; window.frame();
            for (var expected : List.of(SidebarState.Content.SEARCH, SidebarState.Content.GIT, SidebarState.Content.FOLDERS)) {
                window.event(KeyStroke.of(KeyStroke.Key.ARROW_DOWN)); assertEquals(expected, dock.content);
            }
            dock.activate(SidebarState.Content.SEARCH); window.frame();
            assertTrue(dock.placement.header(SidebarState.Content.SEARCH).view() != null);
            assertEquals(2, dock.placement.heights().size());
            var dividerIds = dock.placement.heights().stream().map(SidebarState.HeightDivider::before).toList();
            for (var id : dividerIds) {
                var divider = dock.placement.heights().stream().filter(value -> value.before() == id).findFirst().orElseThrow().view().bounds();
                window.pointer(dev.tuiframe.input.PointerEvent.Kind.PRESS, divider.y(), divider.x() + 2);
                assertTrue(dock.heightStates.get(id).dragging());
                assertEquals(1, dock.heightStates.values().stream().filter(dev.tuiframe.widget.Splitter.State::dragging).count());
                window.pointer(dev.tuiframe.input.PointerEvent.Kind.DRAG, divider.y() + 1, divider.x() + 2);
                window.pointer(dev.tuiframe.input.PointerEvent.Kind.RELEASE, 0, 90);
                assertFalse(dock.heightStates.values().stream().anyMatch(dev.tuiframe.widget.Splitter.State::dragging));
            }
            dock.notesMode(true); dock.activate(SidebarState.Content.GIT); window.frame();
            assertEquals(SidebarState.Content.GIT, dock.content);
            assertNotNull(dock.place(dock.prepareLayout(new Rect(0, 1, 80, 5)), new Rect(0, 0, 80, 6), true));
        }
    }
    private static void git(Path folder, String... args) throws Exception {
        var command = new ArrayList<>(List.of("git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid", "-c", "commit.gpgsign=false",
            "-c", "core.hooksPath=" + folder.resolve("no-hooks")));
        command.addAll(List.of(args));
        var builder = new ProcessBuilder(command).directory(folder.toFile()).redirectErrorStream(true);
        builder.environment().keySet().removeIf(name -> name.startsWith("GIT_"));
        builder.environment().put("GIT_CONFIG_GLOBAL", folder.resolve("no-global-config").toString());
        var process = builder.start(); process.getOutputStream().close();
        String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)); assertEquals(0, process.exitValue(), output);
    }
}
