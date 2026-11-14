package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuiframe.input.KeyStroke;
import dev.tuink.core.GutterDiffMode;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.document.TextReadPendingException;
import dev.tuink.editor.storage.DocumentFileMetadata;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PagedWorkingSetIntegrationTest {
    @TempDir Path directory;

    @Test void anImpossibleViewportShowsOneBoundedErrorAndAllowsANewTabAndQuit() throws Exception {
        AtomicInteger reads = new AtomicInteger();
        Set<Integer> resident = ConcurrentHashMap.newKeySet();
        var eviction = new ArrayDeque<Integer>();
        ImmutableLineSource source = new ImmutableLineSource() {
            @Override public int lineCount() { return 32; }
            @Override public ImmutableText lineText(int line) {
                if (line != 0 && line != 31 && !resident.contains(line)) throw new TextReadPendingException(operation -> {
                    operation.checkCancelled(); reads.incrementAndGet();
                    resident.add(line); eviction.addLast(line);
                    while (eviction.size() > 4) resident.remove(eviction.removeFirst());
                });
                return ImmutableText.of("row" + line);
            }
        };
        try (var window = new EditorWindowFixture(directory, false, List.of("initial"))) {
            window.ui.gutterDiffModeSetting = GutterDiffMode.DISABLED;
            window.active().tabSession().model().replaceLineSource(source, DocumentFileMetadata.newDocument(32));
            window.await(() -> window.screenRow(0).contains("Visible lines exceed"));
            int stopped = reads.get();
            assertTrue(stopped <= 64, "An unchanged impossible frame must have a finite page-read budget");
            for (int index = 0; index < 10; index++) window.frame();
            assertEquals(stopped, reads.get(), "Error frames must not restart page preparation");
            assertTrue(window.controller.acceptsInput());
            window.event(KeyStroke.of(KeyStroke.Key.N, KeyStroke.Modifier.CTRL));
            assertEquals(2, window.tabs.size());
            assertEquals(List.of(""), window.active().tabSession().model().snapshotLines());
            assertFalse(window.screenRow(0).contains("Visible lines exceed"));
            window.event(KeyStroke.of(KeyStroke.Key.Q, KeyStroke.Modifier.CTRL));
            assertFalse(window.controller.running());
        }
    }
}
