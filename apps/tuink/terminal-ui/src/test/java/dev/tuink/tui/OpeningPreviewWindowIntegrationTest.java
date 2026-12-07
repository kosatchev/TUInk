package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.PointerEvent;
import dev.tuiframe.input.TextInput;
import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.session.document.PreparedDocumentOpen;
import dev.tuink.editor.storage.*;
import dev.tuink.storage.jvm.FileBaseline;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import dev.tuink.tui.command.TuinkCommand;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Production input/frame/admission pipeline with a genuinely incomplete worker read. */
class OpeningPreviewWindowIntegrationTest {
    @TempDir Path directory;

    @Test void readOnlyHeadAndTailNavigationLeavesOtherTabsEditableAndPublishesAtTheViewedAnchor() throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(directory, false, List.of("original"), jobs::add);
             var opening = new DelayedOpen(directory.resolve("preview.txt"), false)) {
            var original = window.active();
            opening.start(window, jobs);
            window.frame();
            assertEquals(2, window.tabs.size());
            var loading = window.active();
            assertNotSame(original, loading);
            assertTrue(screen(window).contains("ROW0000|"));
            assertTrue(screen(window).contains("только чтение"));
            window.event(new TextInput("MUST NOT BE INSERTED"));
            window.command(TuinkCommand.DOCUMENT_SAVE);
            window.command(TuinkCommand.DOCUMENT_SAVE_AS);
            assertTrue(window.selected().uiState().modalState.isNone());
            assertEquals(List.of(""), loading.tabSession().model().snapshotLines());
            assertFalse(loading.state().isDirty());
            assertEquals(0, opening.writes.get());
            assertArrayEquals(opening.bytes, Files.readAllBytes(opening.path));

            boolean sawTail = false;
            for (int page = 0; page < 24; page++) {
                window.command(TuinkCommand.CURSOR_PAGE_DOWN);
                String visible = screen(window);
                sawTail |= Pattern.compile("ROW08\\d{2}\\|").matcher(visible).find();
                assertFalse(visible.contains("ROW0400|"), "The unprepared middle must not be invented");
            }
            assertTrue(sawTail, "PageDown must traverse the tail before reaching EOF");
            assertTrue(screen(window).contains("ROW0999|"));
            assertTrue(Pattern.compile("-1\\s+ROW0999\\|").matcher(screen(window)).find());
            window.command(TuinkCommand.CURSOR_DOCUMENT_START);
            assertTrue(screen(window).contains("ROW0000|"));
            window.event(KeyStroke.of(KeyStroke.Key.END, KeyStroke.Modifier.CTRL));
            assertTrue(screen(window).contains("ROW0999|"));

            window.command(TuinkCommand.TAB_PREVIOUS);
            assertSame(original, window.active());
            window.event(new TextInput("editable "));
            assertEquals("editable original", original.tabSession().model().getLine(0));
            assertEquals(List.of(""), loading.tabSession().model().snapshotLines());
            window.command(TuinkCommand.TAB_NEXT);
            assertSame(loading, window.active());
            window.event(KeyStroke.of(KeyStroke.Key.END, KeyStroke.Modifier.CTRL));
            int firstVisibleTailLine = firstTailLine(window);

            opening.finish();
            assertEquals(List.of(""), loading.tabSession().model().snapshotLines(),
                "The worker result cannot mutate the editing owner");
            window.frame();
            assertEquals(2, window.tabs.size(), "Admission must reuse the temporary loading view");
            assertSame(loading.documentSession(), window.active().documentSession());
            assertEquals(loading.documentSession().viewId(), window.active().documentSession().viewId());
            assertEquals(1000, loading.tabSession().model().lineCount());
            assertEquals(opening.lines, loading.tabSession().model().snapshotLines());
            assertEquals(firstVisibleTailLine, loading.state().getCursor().line());
            assertEquals(opening.path, JvmDocumentStorage.pathOf(loading.state().getCurrentResource()));
            assertFalse(screen(window).contains("только чтение"));
            assertEquals("editable original", original.tabSession().model().getLine(0));
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void escapeOrVisibleCancelDiscardsLateCompletionWithoutTouchingTheOriginalTab(boolean clickCancel) throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(directory, false, List.of("original"), jobs::add);
             var opening = new DelayedOpen(directory.resolve("cancel.txt"), false)) {
            if (clickCancel) window.resize(24, 120);
            var original = window.active();
            opening.start(window, jobs);
            window.frame();
            assertEquals(2, window.tabs.size());
            assertTrue(screen(window).contains("ROW0000|"));
            if (clickCancel) {
                int row = rowContaining(window, "[Cancel]");
                int column = window.screenRow(row).indexOf("[Cancel]") + 3;
                window.pointer(PointerEvent.Kind.PRESS, row, column);
            } else window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            assertTrue(opening.prepared.cancelled());
            assertNull(opening.prepared.preview());
            assertEquals(1, window.tabs.size());
            assertSame(original, window.active());
            window.event(new TextInput("kept "));
            opening.finish();
            window.frame();
            assertEquals(1, window.tabs.size(), "A cancelled late result must not create a document");
            assertSame(original, window.active());
            assertEquals("kept original", original.tabSession().model().getLine(0));
            assertArrayEquals(opening.bytes, Files.readAllBytes(opening.path));
            assertEquals(0, opening.writes.get());
        }
    }

    @Test void visibleCancelWorksBeforeTheWorkerPublishesAnyPreview() throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(directory, false, List.of("original"), jobs::add)) {
            window.resize(24, 120);
            var original = window.active();
            var file = Files.writeString(directory.resolve("queued.txt"), "never publish");
            window.controller.openInitialPath(file, DocumentOpenMode.DETECT);
            var request = window.selected().uiState().pendingOpen;
            window.frame();
            int row = rowContaining(window, "[Cancel]");
            int column = window.screenRow(row).indexOf("[Cancel]") + 2;
            window.pointer(PointerEvent.Kind.PRESS, row, column);
            assertTrue(request.operation().cancelled());
            assertFalse(window.documentIo.busy());
            jobs.removeFirst().run();
            window.frame();
            assertSame(original, window.active());
            assertEquals(1, window.tabs.size());
            assertEquals(List.of("original"), original.tabSession().model().snapshotLines());
        }
    }

    @Test void escapeInAnotherTabLeavesTheOpeningRequestAlone() throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(directory, false, List.of("original"), jobs::add);
             var opening = new DelayedOpen(directory.resolve("background.txt"), false)) {
            var original = window.active();
            opening.start(window, jobs);
            window.frame();
            window.command(TuinkCommand.TAB_PREVIOUS);
            assertSame(original, window.active());
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            assertFalse(opening.prepared.cancelled());
            window.command(TuinkCommand.TAB_NEXT);
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            assertTrue(opening.prepared.cancelled());
            opening.finish();
            window.frame();
            assertSame(original, window.active());
            assertEquals(1, window.tabs.size());
        }
    }

    @Test void visibleCancelWorksWhileTheSidebarOwnsKeyboardFocus() throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(directory, false, List.of("original"), jobs::add);
             var opening = new DelayedOpen(directory.resolve("sidebar-cancel.txt"), false)) {
            window.ui.project.open(directory);
            window.resize(24, 200);
            var original = window.active();
            opening.start(window, jobs);
            window.frame();
            assertTrue(screen(window).contains("[Cancel]"), "The click requires a visible action before changing focus");
            window.command(TuinkCommand.EXPLORER_FOCUS);
            assertTrue(window.ui.sidebar.focused);
            int row = rowContaining(window, "[Cancel]");
            int column = window.screenRow(row).indexOf("[Cancel]") + 3;
            window.pointer(PointerEvent.Kind.PRESS, row, column);
            assertTrue(opening.prepared.cancelled());
            assertFalse(window.documentIo.busy());
            assertSame(original, window.active());
            opening.finish();
            window.frame();
            assertEquals(List.of("original"), original.tabSession().model().snapshotLines());
            assertEquals(1, window.tabs.size());
            assertArrayEquals(opening.bytes, Files.readAllBytes(opening.path));
        }
    }

    @Test void openingProgressRefitsItsVisibleCancelActionImmediatelyAfterResize() throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(directory, false, List.of("original"), jobs::add);
             var opening = new DelayedOpen(directory.resolve("resize-cancel.txt"), false)) {
            window.resize(24, 200);
            var original = window.active();
            opening.start(window, jobs);
            window.frame();
            assertTrue(screen(window).contains("[Cancel]"));
            window.resize(24, 100);
            int row = rowContaining(window, "[Cancel]");
            int column = window.screenRow(row).indexOf("[Cancel]") + 3;
            window.pointer(PointerEvent.Kind.PRESS, row, column);
            assertTrue(opening.prepared.cancelled());
            assertFalse(window.documentIo.busy());
            opening.finish();
            window.frame();
            assertSame(original, window.active());
            assertArrayEquals(opening.bytes, Files.readAllBytes(opening.path));
        }
    }

    @Test void aLateReadErrorRemovesThePreviewAndPreservesBothTheOriginalDocumentAndError() throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(directory, false, List.of("original"), jobs::add);
             var opening = new DelayedOpen(directory.resolve("failure.txt"), true)) {
            var original = window.active();
            opening.start(window, jobs);
            window.frame();
            assertTrue(screen(window).contains("ROW0000|"));
            opening.finish();
            window.frame();
            assertFalse(window.documentIo.busy());
            assertNull(opening.prepared.preview());
            assertTrue(window.controller.notificationState().message.contains("late read failure"));
            assertFalse(screen(window).contains("ROW0000|"));
            assertEquals(1, window.tabs.size());
            assertSame(original, window.active());
            assertEquals(List.of("original"), original.tabSession().model().snapshotLines());
            assertTrue(window.tabs.stream().noneMatch(tab -> opening.path.equals(JvmDocumentStorage.pathOf(tab.state().getCurrentResource()))));
            window.event(new TextInput("after failure "));
            assertEquals(List.of("after failure original"), window.active().tabSession().model().snapshotLines());
        }
    }

    @Test void finishingWhileTheScrollbarIsHeldWaitsForReleaseAndKeepsTheTailAnchor() throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(directory, false, List.of("original"), jobs::add);
             var opening = new DelayedOpen(directory.resolve("drag.txt"), false)) {
            opening.start(window, jobs);
            window.frame();
            var loading = window.active();
            List<Integer> track = scrollbarRows(window);
            int bottom = track.getLast();
            window.pointer(PointerEvent.Kind.PRESS, track.getFirst(), window.width - 1);
            window.pointer(PointerEvent.Kind.DRAG, bottom, window.width - 1);
            assertTrue(screen(window).contains("ROW0999|"));
            int anchor = firstTailLine(window);
            opening.finish();
            window.frame();
            assertEquals(List.of(""), loading.tabSession().model().snapshotLines(),
                "Full publication must not move the scrollbar under a held pointer");
            assertTrue(screen(window).contains("только чтение"));
            window.pointer(PointerEvent.Kind.RELEASE, bottom, window.width - 1);
            assertEquals(2, window.tabs.size());
            assertSame(loading.documentSession(), window.active().documentSession());
            assertEquals(loading.documentSession().viewId(), window.active().documentSession().viewId());
            assertEquals(opening.lines, loading.tabSession().model().snapshotLines());
            assertEquals(anchor, loading.state().getCursor().line());
            assertFalse(screen(window).contains("только чтение"));
        }
    }

    @Test void aFailedReadWhileTheScrollbarIsHeldReleasesThePreviewAndReportsTheErrorImmediately() throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(directory, false, List.of("original"), jobs::add);
             var opening = new DelayedOpen(directory.resolve("drag-failure.txt"), true)) {
            var original = window.active();
            opening.start(window, jobs);
            window.frame();
            List<Integer> track = scrollbarRows(window);
            int bottom = track.getLast();
            window.pointer(PointerEvent.Kind.PRESS, track.getFirst(), window.width - 1);
            window.pointer(PointerEvent.Kind.DRAG, bottom, window.width - 1);
            assertTrue(screen(window).contains("ROW0999|"));
            opening.finish();
            window.frame();
            assertFalse(window.documentIo.busy());
            assertNull(opening.prepared.preview());
            assertEquals(1, window.tabs.size(), "A failed held preview must not wait for a release it can no longer receive");
            assertSame(original, window.active());
            assertTrue(window.controller.notificationState().message.contains("late read failure"));
            assertFalse(screen(window).contains("ROW0999|"));
            window.pointer(PointerEvent.Kind.RELEASE, bottom, window.width - 1);
            assertEquals(1, window.tabs.size());
            assertEquals(List.of("original"), original.tabSession().model().snapshotLines());
        }
    }

    private static String screen(EditorWindowFixture window) {
        return IntStream.range(0, window.height).mapToObj(window::screenRow).collect(Collectors.joining("\n"));
    }

    private static int rowContaining(EditorWindowFixture window, String token) {
        for (int row = 0; row < window.height; row++) if (window.screenRow(row).contains(token)) return row;
        throw new AssertionError("No visible " + token + " in\n" + screen(window));
    }

    private static int firstTailLine(EditorWindowFixture window) {
        var matcher = Pattern.compile("(?m)^\\s*-\\d+\\s+ROW(\\d{4})\\|").matcher(screen(window));
        assertTrue(matcher.find(), "The tail must have visible negative line numbers\n" + screen(window));
        return Integer.parseInt(matcher.group(1));
    }

    private static List<Integer> scrollbarRows(EditorWindowFixture window) {
        return IntStream.range(0, window.height).filter(row -> {
            String text = window.screenRow(row);
            return text.endsWith("│") || text.endsWith("█");
        }).boxed().toList();
    }

    private static final class DelayedOpen implements AutoCloseable {
        final Path path;
        final List<String> lines = IntStream.range(0, 1000).mapToObj(index -> "ROW%04d|data".formatted(index)).toList();
        final byte[] bytes = String.join("\n", lines).getBytes(StandardCharsets.UTF_8);
        final CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1);
        final AtomicInteger writes = new AtomicInteger();
        final PreparedDocumentOpen prepared;
        private Thread worker;

        DelayedOpen(Path path, boolean fail) throws IOException {
            this.path = path.toAbsolutePath().normalize();
            Files.write(this.path, bytes);
            DocumentResource physical = JvmDocumentStorage.resource(this.path);
            Thread owner = Thread.currentThread();
            DocumentStorage storage = new DocumentStorage() {
                @Override public DocumentLoad load(DocumentResource resource, DocumentOpenMode mode, boolean missing) {
                    throw new AssertionError("The detached context port is required");
                }
                @Override public DocumentLoad load(DocumentResource resource, DocumentOpenMode mode, boolean missing,
                    DocumentOpenContext context) throws IOException {
                    assertNotSame(owner, Thread.currentThread(), "Opening I/O belongs to the worker");
                    assertEquals(ResourceMode.MEMORY, context.resourceMode());
                    context.operation().progress(StorageOperation.Phase.STAGING, 4096, bytes.length);
                    context.publishPreview(new DocumentOpenPreview(lines.subList(0, 200), lines.subList(800, 1000),
                        true, true, "UTF-8", true, bytes.length, false, false));
                    started.countDown();
                    try { if (!release.await(10, TimeUnit.SECONDS)) throw new IOException("Test read was not released"); }
                    catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IOException(interrupted); }
                    if (fail) throw new IOException("late read failure");
                    return DocumentLoad.fromSource(physical, ImmutableLineSources.fromStringBacked(lines),
                        DocumentFileMetadata.newDocument(lines.size()), FileBaseline.fromBytes(DelayedOpen.this.path, bytes),
                        SaveDisposition.REPLACE_EXISTING);
                }
                @Override public SaveTarget inspect(DocumentResource resource, ResourceBinding current) { throw new AssertionError("Save is disabled"); }
                @Override public boolean isCurrentTarget(DocumentResource resource, ResourceBinding current) { return true; }
                @Override public SavedDocument write(DocumentSave request, SaveAuthorization authorization) {
                    writes.incrementAndGet(); throw new AssertionError("Read-only preview cannot save");
                }
            };
            DocumentResource input = new DocumentResource() {
                @Override public ResourceId id() { return physical.id(); }
                @Override public String displayName() { return physical.displayName(); }
                @Override public String nameHint() { return physical.nameHint(); }
                @Override public DocumentStorage storage() { return storage; }
            };
            prepared = new PreparedDocumentOpen(input, DocumentOpenMode.DETECT, false, ResourceMode.MEMORY);
        }

        void start(EditorWindowFixture window, ArrayDeque<Runnable> jobs) throws Exception {
            window.controller.openInitialPath(path, prepared);
            assertFalse(jobs.isEmpty());
            worker = new Thread(jobs.removeFirst(), "opening-preview-test-read");
            worker.start();
            assertTrue(started.await(5, TimeUnit.SECONDS));
        }

        void finish() throws InterruptedException {
            release.countDown();
            worker.join(5000);
            assertFalse(worker.isAlive(), "The detached read must finish");
        }

        @Override public void close() throws InterruptedException {
            release.countDown();
            if (worker != null) { worker.join(5000); assertFalse(worker.isAlive()); }
        }
    }
}
