package dev.tuink.tui;

import dev.tuink.workbench.presentation.DocumentPreview;
import static org.junit.jupiter.api.Assertions.*;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.TextInput;
import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.tui.command.TuinkCommand;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Save All crosses frozen/live owners; cancelling its last question revokes only the quit continuation. */
class WindowSaveLifecycleIntegrationTest {
    @TempDir Path directory;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void quitSavesTheFrozenOwnerBeforeTheLiveDraftAndCancellationDoesNotLeakIntoALaterSave(boolean cancelQuit)
        throws Exception {
        var tasks = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(directory, "frozen.md", false, List.of("# Original"), tasks::add)) {
            window.ui.confirmOnCloseSetting = true;
            var preview = window.captureStandalonePreview();
            var frozen = ((DocumentPreview.ClosedSnapshot) preview.source()).subject();
            assertTrue(frozen.replaceContent(frozen.source().text().revision(),
                ImmutableLineSources.fromStringBacked(List.of("frozen # Original")), frozen.metadata()));
            window.command(TuinkCommand.TAB_NEW);
            window.event(new TextInput("live draft"));
            var live = window.active().documentSession();

            window.command(TuinkCommand.APP_QUIT);
            window.event(new TextInput("y"));
            assertTrue(window.controller.running());
            assertTrue(window.documentIo.busy());
            assertEquals(1, tasks.size());
            assertEquals("# Original", Files.readString(window.document));
            tasks.remove().run();
            assertTrue(frozen.unsavedExternalChanges(), "worker completion cannot accept the frozen receipt");
            window.frame();
            window.await(() -> window.selected().uiState().modalState.isSaveAs());

            assertEquals("frozen # Original", Files.readString(window.document));
            assertFalse(frozen.unsavedExternalChanges());
            assertSame(live, window.active().documentSession());
            assertSame(frozen, ((DocumentPreview.ClosedSnapshot) ((PreviewTab)
                window.context.presentation(preview.presentationId())).source()).subject());
            assertTrue(live.document().status().dirty());
            assertTrue(window.controller.running(), "the next owner's filename is still unanswered");

            if (cancelQuit) {
                window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
                assertTrue(window.controller.running());
                assertTrue(window.selected().uiState().modalState.isNone());
                assertTrue(live.document().status().dirty());
                window.command(TuinkCommand.DOCUMENT_SAVE);
                assertTrue(window.selected().uiState().modalState.isSaveAs());
            }

            Path target = directory.resolve("live.txt");
            window.event(KeyStroke.of(KeyStroke.Key.A, KeyStroke.Modifier.CTRL));
            window.event(new TextInput(target.toString()));
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            for (int phase = 0; window.documentIo.busy() && phase < 4; phase++) {
                assertFalse(tasks.isEmpty(), "each detached phase must have a queued worker");
                tasks.remove().run();
                window.frame();
            }
            assertFalse(window.documentIo.busy());
            assertTrue(tasks.isEmpty());
            assertEquals("live draft", Files.readString(target));
            assertFalse(live.document().status().dirty());
            assertEquals(cancelQuit, window.controller.running(), "an explicit save after cancellation cannot revive Quit");
        }
    }
}
