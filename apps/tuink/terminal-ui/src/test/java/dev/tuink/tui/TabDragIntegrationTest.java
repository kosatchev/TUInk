package dev.tuink.tui;

import dev.tuink.workbench.presentation.DocumentPreview;
import static org.junit.jupiter.api.Assertions.*;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.PointerEvent;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import dev.tuink.tui.command.TuinkCommand;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TabDragIntegrationTest {
    @TempDir Path directory;

    @Test
    void draggingAnInactiveDirtyTabKeepsItsDocumentAndActivatesItBeforeTheHold() throws Exception {
        try (var window = new EditorWindowFixture(directory, "a.txt", false, List.of("first"))) {
            var first = window.selected();
            var second = addSource(window, "b.txt", "second");
            var third = addSource(window, "c.txt", "third");
            window.command(TuinkCommand.TAB_NEXT);
            window.event(new dev.tuiframe.input.TextInput("draft "));
            window.command(TuinkCommand.TAB_PREVIOUS);
            window.pointer(PointerEvent.Kind.PRESS, 1, column(window, "b.txt"));
            assertEquals(second.presentationId(), window.selected().presentationId());
            Thread.sleep(525L);
            window.pointer(PointerEvent.Kind.DRAG, 1, window.width - 2);
            assertTrue(window.screenRow(1).contains("│"));
            window.pointer(PointerEvent.Kind.RELEASE, 1, window.width - 2);

            assertEquals(List.of(first.presentationId(), third.presentationId(), second.presentationId()),
                window.context.presentations().stream().map(WindowTab::presentationId).toList());
            assertSame(second.documentSession(), window.active().documentSession());
            assertEquals(List.of("draft second"), window.active().tabSession().model().snapshotLines());
            assertTrue(window.active().state().isDirty());
            assertEquals("second", Files.readString(directory.resolve("b.txt")));
            window.command(TuinkCommand.TAB_PREVIOUS);
            assertEquals(third.presentationId(), window.selected().presentationId());
            window.command(TuinkCommand.TAB_NEXT);
            assertEquals(second.presentationId(), window.selected().presentationId());
            window.command(TuinkCommand.TAB_CLOSE);
            assertTrue(window.selected().uiState().modalState.isCloseTabConfirm());
        }
    }

    @Test
    void earlyMovementAndKeyboardInputCancelReorderingAndOutsideReleaseDoesNotSelectDocumentText() throws Exception {
        try (var window = new EditorWindowFixture(directory, "a.txt", false, List.of("first"))) {
            addSource(window, "b.txt", "second");
            var order = window.context.presentations().stream().map(WindowTab::presentationId).toList();
            int origin = column(window, "a.txt");
            window.pointer(PointerEvent.Kind.PRESS, 1, origin);
            window.pointer(PointerEvent.Kind.DRAG, 1, origin + 1);
            window.pointer(PointerEvent.Kind.DRAG, 1, origin);
            Thread.sleep(525L);
            window.pointer(PointerEvent.Kind.DRAG, 1, window.width - 2);
            window.pointer(PointerEvent.Kind.RELEASE, 1, window.width - 2);
            assertEquals(order, window.context.presentations().stream().map(WindowTab::presentationId).toList());

            window.pointer(PointerEvent.Kind.PRESS, 1, origin);
            Thread.sleep(525L);
            window.pointer(PointerEvent.Kind.DRAG, 1, window.width - 2);
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            window.pointer(PointerEvent.Kind.RELEASE, 1, window.width - 2);
            assertEquals(order, window.context.presentations().stream().map(WindowTab::presentationId).toList());

            window.pointer(PointerEvent.Kind.PRESS, 1, origin);
            Thread.sleep(525L);
            window.pointer(PointerEvent.Kind.DRAG, 5, 6);
            window.pointer(PointerEvent.Kind.RELEASE, 5, 6);
            assertEquals(order, window.context.presentations().stream().map(WindowTab::presentationId).toList());
            assertFalse(window.active().state().hasSelection());
            assertEquals(List.of("first"), window.active().tabSession().model().snapshotLines());
        }
    }

    @Test
    void draggingAPreviewChangesOnlyItsPositionAndPreservesItsSourceLink() throws Exception {
        try (var window = new EditorWindowFixture(directory, "a.md", false, List.of("# first"))) {
            var source = window.active();
            window.command(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW);
            window.await(() -> window.preview().ready());
            var preview = assertInstanceOf(PreviewTab.class, window.selected());
            var third = addSource(window, "b.txt", "second");
            window.pointer(PointerEvent.Kind.PRESS, 1, column(window, "Preview"));
            Thread.sleep(525L);
            window.pointer(PointerEvent.Kind.DRAG, 1, window.width - 2);
            window.pointer(PointerEvent.Kind.RELEASE, 1, window.width - 2);

            assertEquals(List.of(source.presentationId(), third.presentationId(), preview.presentationId()),
                window.context.presentations().stream().map(WindowTab::presentationId).toList());
            assertEquals(preview.presentationId(), window.selected().presentationId());
            assertEquals(source.documentSession().viewId(),
                assertInstanceOf(DocumentPreview.LiveSource.class, ((PreviewTab) window.selected()).source()).viewId());
            assertSame(source.documentSession().document(), window.context.source(source.documentSession().viewId()).documentSession().document());
            window.command(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW);
            assertEquals(source.presentationId(), window.selected().presentationId());
        }
    }

    @Test
    void holdingADragAtTheRightArrowScrollsWithoutAdditionalMotionAndAllowsDroppingPastHiddenTabs() throws Exception {
        try (var window = new EditorWindowFixture(directory, "a.txt", false, List.of("first"))) {
            for (int index = 0; index < 8; index++) addSource(window, "tab-" + index + ".txt", "text");
            window.resize(16, 36);
            var source = window.selected().presentationId();
            window.pointer(PointerEvent.Kind.PRESS, 1, column(window, "a.txt"));
            Thread.sleep(525L);
            window.pointer(PointerEvent.Kind.DRAG, 1, window.width - 1);
            window.await(() -> window.screenRow(1).contains("tab-7.txt") && !window.screenRow(1).endsWith("▶"));
            assertEquals(source, window.selected().presentationId());
            window.pointer(PointerEvent.Kind.RELEASE, 1, window.width - 1);
            assertEquals(source, window.context.presentations().getLast().presentationId());
            assertEquals(source, window.selected().presentationId());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void resizingOrHidingTheStripCancelsAnArmedDragBeforeTheLateRelease(boolean hide) throws Exception {
        try (var window = new EditorWindowFixture(directory, "a.txt", false, List.of("first"))) {
            addSource(window, "b.txt", "second");
            var order = window.context.presentations().stream().map(WindowTab::presentationId).toList();
            window.pointer(PointerEvent.Kind.PRESS, 1, column(window, "a.txt"));
            Thread.sleep(525L);
            window.pointer(PointerEvent.Kind.DRAG, 1, window.width - 2);
            if (hide) window.command(TuinkCommand.VIEW_TOGGLE_TAB_BAR);
            else window.resize(20, 60);
            window.pointer(PointerEvent.Kind.RELEASE, 1, window.width - 2);
            assertEquals(order, window.context.presentations().stream().map(WindowTab::presentationId).toList());
            assertFalse(window.active().state().hasSelection());
        }
    }

    private TerminalEditorApp.EditorTab addSource(EditorWindowFixture window, String name, String text) throws Exception {
        Path path = Files.writeString(directory.resolve(name), text);
        var source = window.host.newEditorTab();
        source.tabSession().engine().open(JvmDocumentStorage.resource(path));
        window.context.addAll(List.of(source));
        window.frame();
        return source;
    }

    private static int column(EditorWindowFixture window, String label) {
        int column = window.screenRow(1).indexOf(label);
        assertTrue(column >= 0, "Tab caption must be visible: " + window.screenRow(1));
        return column;
    }
}
