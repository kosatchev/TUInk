package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuiframe.geometry.Point;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.PointerEvent;
import dev.tuink.tui.command.TuinkCommand;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class PaletteScrollbarCaptureIntegrationTest {
    @TempDir Path root;

    @ParameterizedTest
    @EnumSource(value = SidebarState.Content.class, names = {"HISTORY", "GIT_BRANCHES", "GIT"})
    void windowRoutesScrollbarGesturesAndCancelsBeforePaletteBoundaries(SidebarState.Content content) throws Exception {
        git("init", "-b", "main");
        for (int i = 0; i < 24; i++) {
            Files.writeString(root.resolve("file.txt"), "version " + i + "\n");
            git("add", "file.txt"); git("commit", "-m", "VERSION_" + i);
            git("branch", "topic-" + i);
        }
        for (int i = 0; i < 40; i++) Files.writeString(root.resolve("untracked-" + i), "new");
        byte[] index = Files.readAllBytes(root.resolve(".git/index"));
        String head = git("rev-parse", "HEAD");
        try (var window = new EditorWindowFixture(root, "file.txt", false, List.of("version 23", ""))) {
            window.resize(32, 100); window.controller.openFolder(root);
            long revision = window.active().tabSession().model().revision();
            for (int boundary = 0; boundary < 6; boundary++) {
                window.command(content == SidebarState.Content.HISTORY ? TuinkCommand.FILE_HISTORY : content == SidebarState.Content.GIT ? TuinkCommand.GIT_OPEN : TuinkCommand.GIT_BRANCHES);
                window.ui.sidebar.maximized = content; window.frame();
                window.await(() -> scrollbar(window, content) != null && (content == SidebarState.Content.GIT_BRANCHES
                    ? !window.ui.sidebar.branches.loading() && !window.ui.sidebar.branches.catalogRequested()
                    : content == SidebarState.Content.GIT ? window.ui.sidebar.git.rows().contains("▾ Untracked (40)")
                    : !window.ui.sidebar.history.reading() && window.ui.sidebar.history.loaded() == 24));
                window.event(content == SidebarState.Content.GIT ? KeyStroke.of(KeyStroke.Key.HOME) : KeyStroke.of(KeyStroke.Key.HOME, KeyStroke.Modifier.CTRL));
                int before = content == SidebarState.Content.GIT_BRANCHES ? window.ui.sidebar.branches.tree.firstVisible() : 0;
                Point thumb = scrollbar(window, content);
                window.pointer(PointerEvent.Kind.PRESS, thumb.y(), thumb.x());
                if (content == SidebarState.Content.GIT_BRANCHES)
                    assertTrue(window.ui.sidebar.placement.branches().pointerCaptureActive(), "thumb capture boundary=" + boundary + " thumb=" + thumb);
                // Captured drags must keep reaching the palette beyond its clip.
                window.pointer(PointerEvent.Kind.DRAG, window.height - 2, window.width - 2);
                Point moved = scrollbar(window, content);
                assertNotNull(moved);
                assertTrue(moved.y() > thumb.y(), "drag must move the thumb: " + content + " boundary=" + boundary);
                if (content == SidebarState.Content.GIT_BRANCHES)
                    assertTrue(window.ui.sidebar.branches.tree.firstVisible() > before, "captured drag boundary=" + boundary + " before=" + before + " after=" + window.ui.sidebar.branches.tree.firstVisible() + " active=" + window.ui.sidebar.placement.branches().pointerCaptureActive());
                switch (boundary) {
                    case 0 -> window.pointer(PointerEvent.Kind.RELEASE, 0, window.width - 1);
                    case 1 -> window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
                    case 2 -> window.resize(28, 90);
                    case 3 -> {
                        var header = window.ui.sidebar.placement.header(content).view().bounds();
                        window.pointer(PointerEvent.Kind.PRESS, header.y(), header.x());
                        window.pointer(PointerEvent.Kind.RELEASE, header.y(), header.x());
                    }
                    case 4 -> window.event(KeyStroke.of(KeyStroke.Key.B, KeyStroke.Modifier.CTRL));
                    case 5 -> {
                        Files.move(root.resolve(".git"), root.resolve("git-backup"));
                        requestRefreshWithoutKeyboard(window);
                        window.await(() -> !window.ui.gitAvailable && !window.ui.fileHistoryAvailable);
                        assertNull(window.ui.sidebar.placement == null ? null : window.ui.sidebar.placement.git());
                        Files.move(root.resolve("git-backup"), root.resolve(".git"));
                        requestRefreshWithoutKeyboard(window); window.await(() -> window.ui.gitAvailable);
                    }
                    default -> throw new AssertionError();
                }
                window.pointer(PointerEvent.Kind.MOVE, 0, 0);
                window.pointer(PointerEvent.Kind.RELEASE, 0, 0);
                assertEquals(revision, window.active().tabSession().model().revision());
                assertEquals("version 23\n", Files.readString(window.document));
            }
        }
        assertArrayEquals(index, Files.readAllBytes(root.resolve(".git/index")));
        assertEquals(head, git("rev-parse", "HEAD"));
    }

    /** Schedule external discovery without a key press, which would itself cancel the gesture. */
    private static void requestRefreshWithoutKeyboard(EditorWindowFixture window) throws Exception {
        for (String name : List.of("repository", "fileHistoryRepository")) {
            var field = EditorWindowController.class.getDeclaredField(name); field.setAccessible(true);
            ((dev.tuink.workbench.git.RepositoryCoordinator) field.get(window.controller)).refresh();
        }
        window.frame();
    }

    private static Point scrollbar(EditorWindowFixture window, SidebarState.Content content) {
        var placement = window.ui.sidebar.placement;
        if (placement == null) return null;
        Rect bounds = content == SidebarState.Content.HISTORY
            ? placement.history() == null ? null : placement.history().bounds()
            : content == SidebarState.Content.GIT ? placement.git() == null ? null : placement.git().bounds()
            : placement.branches() == null ? null : placement.branches().bounds();
        if (bounds == null) return null;
        for (int y = bounds.y(); y < bounds.bottomExclusive(); y++) {
            String row = window.screenRow(y);
            for (int x = bounds.x(); x < bounds.rightExclusive(); x++) if (row.charAt(x) == '█') return new Point(x, y);
        }
        return null;
    }

    private String git(String... arguments) throws Exception {
        var args = new ArrayList<>(List.of("git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
            "-c", "commit.gpgsign=false", "-c", "core.hooksPath=" + root.resolve("no-hooks")));
        args.addAll(List.of(arguments));
        var builder = new ProcessBuilder(args).directory(root.toFile()).redirectErrorStream(true);
        builder.environment().keySet().removeIf(key -> key.startsWith("GIT_"));
        builder.environment().put("GIT_CONFIG_GLOBAL", root.resolve("no-global-config").toString());
        var process = builder.start(); process.getOutputStream().close();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(process.waitFor(10, TimeUnit.SECONDS)); assertEquals(0, process.exitValue(), output);
        return output;
    }
}
