package dev.tuiframe.explorer.ui;

import static org.junit.jupiter.api.Assertions.*;
import static dev.tuiframe.explorer.file.FileTreeTestSupport.awaitLoaded;
import dev.tuiframe.explorer.file.FileTreeModel;
import dev.tuiframe.cell.*;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.style.CellStyle;
import dev.tuiframe.widget.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileTreeDecorationTest {
    @TempDir Path directory;
    @Test void cachedExternalRowsNeverBecomeOperationPathsAndRetainedFramesKeepTheirOwnDecorations() throws Exception {
        Path file = Files.writeString(directory.resolve("file [A]*\n.txt"), "content");
        try (var model = new FileTreeModel(directory, true, true, false)) {
            var snapshot = awaitLoaded(model);
            var entry = snapshot.entries().stream().filter(value -> value.path().equals(file)).findFirst().orElseThrow();
            int index = snapshot.entries().indexOf(entry);
            var decorations = new HashMap<Path, TreeView.Decoration>(); decorations.put(file, new TreeView.Decoration("[Q]", null));
            var view = FileTreeView.fromSnapshot(snapshot, true, true, FileTreeView.DirectoryActivation.NAVIGATE, decorations);
            var state = new FileTreeView.State(entry.id(), new TreeView.State(index, 0, 0), snapshot.revision(), null, 0);
            var bounds = new Rect(0, 0, 65, 7); var placement = view.place(bounds, state, bounds, true);
            decorations.put(file, new TreeView.Decoration("[OTHER]", null)); Files.delete(file);
            var cells = new CellBuffer(7, 65); placement.paint(new Canvas(cells), Theme.fixed(CellStyle.DEFAULT));
            assertTrue(text(cells).contains("[Q]")); assertFalse(text(cells).contains("[OTHER]"));
            var open = assertInstanceOf(FileTreeView.FileRequested.class, placement.handle(KeyStroke.of(KeyStroke.Key.ENTER), 1, 0).output().orElseThrow());
            assertEquals(file, open.file()); assertEquals(entry.id(), open.state().selectedId());
            var narrow = view.place(new Rect(0, 0, 16, 7), state, bounds, true);
            assertEquals(0, narrow.sizeColumnWidth()); assertEquals(entry.id(), narrow.state().selectedId());
        }
    }
    private static String text(CellBuffer cells) {
        var value = new StringBuilder(); for (int row = 0; row < cells.rows(); row++) for (int col = 0; col < cells.cols(); col++) value.append(cells.get(row,col).grapheme()); return value.toString();
    }
}
