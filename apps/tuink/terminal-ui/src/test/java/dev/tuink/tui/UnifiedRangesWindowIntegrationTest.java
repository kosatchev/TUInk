package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuiframe.geometry.Point;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.PasteEvent;
import dev.tuiframe.input.PointerEvent;
import dev.tuiframe.input.TextInput;
import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.session.document.PreparedDocumentOpen;
import dev.tuink.editor.storage.*;
import dev.tuink.editor.storage.log.*;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import dev.tuink.tui.command.TuinkCommand;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Real frame/input routing with a worker-controlled preparation boundary, without large disk fixtures. */
class UnifiedRangesWindowIntegrationTest {
    @TempDir Path directory;
    private static final Pattern ROW = Pattern.compile("ROW(\\d{4})\\|");

    @Test void ordinaryOpeningExposesNewPrefixRowsBeforeAdmissionAndPageDownTraversesEveryAvailableHeadRow()
        throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(directory, false, List.of("original document"), jobs::add);
             var controlled = new ControlledOpen(directory.resolve("ordinary-ranges.txt"), false)) {
            window.controller.openInitialPath(controlled.path, controlled.prepared);
            controlled.start(jobs.removeFirst());
            assertTrue(controlled.entered.await(5, TimeUnit.SECONDS));
            pump(window, () -> screen(window).contains("ROW0000|"));
            assertTrue(window.documentIo.busy());
            assertEquals(2000, controlled.context.get().preview().headLines().size());
            assertEquals(200, controlled.context.get().preview().tailLines().size());
            assertTrue(screen(window).contains("▒"), "the unavailable middle must have its own painted track");

            byte[] bytes = Files.readAllBytes(controlled.path);
            window.event(new TextInput("MUST STAY READONLY"));
            window.command(TuinkCommand.DOCUMENT_SAVE);
            assertFalse(window.active().state().isDirty());
            assertArrayEquals(bytes, Files.readAllBytes(controlled.path));

            Point headThumb = window.verticalThumb(true);
            int middle = rowWithGlyph(window, headThumb.x(), '▒');
            int first = firstVisibleSourceRow(window);
            window.pointer(PointerEvent.Kind.PRESS, middle, headThumb.x());
            window.pointer(PointerEvent.Kind.RELEASE, middle, headThumb.x());
            assertEquals(first, firstVisibleSourceRow(window), "the unavailable track must not invent a file position");

            controlled.advance(2500);
            pump(window, () -> controlled.prepared.readyRange() != null
                && controlled.prepared.readyRange().source().lineCount() == 2500);
            window.event(KeyStroke.of(KeyStroke.Key.HOME, KeyStroke.Modifier.CTRL));
            int highestHeadSeen = -1;
            var seenHeadRows = new java.util.BitSet(2500);
            boolean sawNewPrefix = false, reachedTail = false;
            for (int page = 0; page < 260; page++) {
                for (int row : visibleSourceRows(window)) {
                    if (row < 2500) { highestHeadSeen = Math.max(highestHeadSeen, row); seenHeadRows.set(row); }
                    sawNewPrefix |= row >= 2000 && row < 2500;
                    if (row >= 4800) {
                        assertEquals(2499, highestHeadSeen,
                            "PgDn may reach the tail only after showing the end of the entire prepared prefix");
                        assertEquals(2500, seenHeadRows.cardinality(), "every available head row must have passed through the viewport");
                        reachedTail = true;
                    }
                }
                if (reachedTail) break;
                window.command(TuinkCommand.CURSOR_PAGE_DOWN);
            }
            assertTrue(sawNewPrefix, "rows beyond the initial 2000 must become readable while the worker is blocked");
            assertTrue(reachedTail);
            assertFalse(controlled.finished(), "viewport access must not wait for the complete load");
            assertFalse(screen(window).contains("ROW2500|"), "the unprepared middle is not an available row");

            window.event(KeyStroke.of(KeyStroke.Key.END, KeyStroke.Modifier.CTRL));
            pump(window, () -> screen(window).contains("ROW4999|"));
            assertTrue(window.verticalThumb(true).y() > headThumb.y(), "the thumb follows the shown bottom rows");
            assertTrue(window.documentIo.busy());
            assertFalse(window.active().state().isDirty());
            controlled.finish();
            pump(window, () -> !window.documentIo.busy());
            assertEquals(5000, window.active().tabSession().model().lineCount());
            assertEquals(controlled.path, JvmDocumentStorage.pathOf(window.active().state().getCurrentResource()));
            assertFalse(screen(window).contains("▒"), "the ordinary track replaces the incomplete range track");
            assertArrayEquals(bytes, Files.readAllBytes(controlled.path));
        }
    }

    @Test void logStartsAtTheLiveTailButCtrlHomeAndGrowingHistoryAreReadableWhileInitialPreparationIsBlocked()
        throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(directory, false, List.of("original document"), jobs::add, false);
             var controlled = new ControlledOpen(directory.resolve("live-ranges.log"), true)) {
            window.controller.openInitialPath(controlled.path, controlled.prepared);
            controlled.start(jobs.removeFirst());
            assertTrue(controlled.entered.await(5, TimeUnit.SECONDS));
            pump(window, () -> window.selected().uiState().log != null && screen(window).contains("ROW4999|"));
            var log = window.selected().uiState().log;
            assertFalse(log.baseReady());
            assertEquals(200, controlled.context.get().preview().headLines().size());
            assertEquals(2000, controlled.context.get().preview().tailLines().size());
            assertTrue(screen(window).contains("▒"));
            assertTrue(screen(window).contains("[Disable log]"));
            assertTrue(screen(window).contains("[Cancel]"));

            window.event(KeyStroke.of(KeyStroke.Key.HOME, KeyStroke.Modifier.CTRL));
            pump(window, () -> screen(window).contains("ROW0000|"));
            assertFalse(log.ranges.following());
            assertFalse(log.baseReady(), "Ctrl+Home must use the initial head before the full editor model exists");
            window.event(new TextInput("BLOCKED IN EARLY HEAD"));
            assertFalse(window.active().state().isDirty());

            controlled.advance(400);
            pump(window, () -> log.ranges.available().headCount() == 400);
            boolean sawNewHistory = false;
            for (int page = 0; page < 35; page++) {
                sawNewHistory |= visibleSourceRows(window).stream().anyMatch(row -> row >= 200 && row < 400);
                if (sawNewHistory) break;
                window.command(TuinkCommand.CURSOR_PAGE_DOWN);
            }
            assertTrue(sawNewHistory);
            assertFalse(log.baseReady());
            Files.writeString(controlled.path, "\nTAIL_WHILE_PREFIX_BLOCKED", StandardOpenOption.APPEND);
            pump(window, () -> log.view.latest() != null
                && log.view.latest().lines().contains("TAIL_WHILE_PREFIX_BLOCKED"));
            assertFalse(screen(window).contains("TAIL_WHILE_PREFIX_BLOCKED"), "manual history viewing stays pinned");
            window.event(KeyStroke.of(KeyStroke.Key.END, KeyStroke.Modifier.CTRL));
            pump(window, () -> screen(window).contains("TAIL_WHILE_PREFIX_BLOCKED"));
            assertTrue(log.ranges.following());
            assertTrue(window.documentIo.busy());
            assertFalse(controlled.finished());
            assertEquals(0, controlled.writes.get());
            controlled.finish();
            pump(window, () -> !window.documentIo.busy() && log.baseReady());
            assertTrue(screen(window).contains("[Disable log]"));
            assertFalse(screen(window).contains("[Cancel]"));
            assertEquals(0, controlled.writes.get());
        }
    }

    @Test void fixedQuerySurvivesProgressAndAdmissionUntilExplicitRefreshThenReturnsToEditing() throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(directory, false, List.of("original document"), jobs::add);
             var controlled = new ControlledOpen(directory.resolve("fixed-search.txt"), false)) {
            window.controller.openInitialPath(controlled.path, controlled.prepared);
            controlled.start(jobs.removeFirst());
            assertTrue(controlled.entered.await(5, TimeUnit.SECONDS));
            pump(window, () -> screen(window).contains("ROW0000|"));
            window.command(TuinkCommand.SEARCH_OPEN);
            window.event(new TextInput("ROW"));
            pump(window, () -> screen(window).contains("Найдено: 2200 · частично"));

            controlled.advance(2500);
            pump(window, () -> controlled.prepared.readyRange() != null);
            assertTrue(screen(window).contains("Найдено: 2200 · частично"));
            controlled.finish();
            pump(window, () -> !window.documentIo.busy() && window.active().uiState().partialView != null);
            assertEquals(5000, window.active().tabSession().model().lineCount());
            assertTrue(screen(window).contains("Файл готов"));
            assertTrue(screen(window).contains("Найдено: 2200 · частично"),
                "admission must not silently change a captured query to the complete document");

            window.event(KeyStroke.of(KeyStroke.Key.F5));
            pump(window, () -> screen(window).contains("Найдено: 5000") && !screen(window).contains("частично"));
            window.command(TuinkCommand.SEARCH_CLOSE);
            assertNull(window.active().uiState().partialView);
            window.event(new TextInput("edit after query"));
            assertTrue(window.active().state().isDirty());
        }
    }

    @Test void admittedCapturedSearchHandlesWindowCommandsWithoutAnOpeningOwner() throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(directory, false, List.of("original document"), jobs::add);
             var controlled = new ControlledOpen(directory.resolve("admitted-search.txt"), false)) {
            window.controller.openInitialPath(controlled.path, controlled.prepared);
            controlled.start(jobs.removeFirst());
            assertTrue(controlled.entered.await(5, TimeUnit.SECONDS));
            pump(window, () -> screen(window).contains("ROW0000|"));
            window.command(TuinkCommand.SEARCH_OPEN);
            window.event(new TextInput("ROW"));
            pump(window, () -> screen(window).contains("Найдено: 2200 · частично"));
            controlled.finish();
            pump(window, () -> !window.documentIo.busy() && window.active().uiState().partialView != null);
            var partial = window.active().uiState().partialView;
            var scope = partial.search.scope();
            window.command(TuinkCommand.SEARCH_NEXT);
            pump(window, () -> partial.search.selected() != null && !partial.search.busy());
            var hit = partial.search.selected();

            assertDoesNotThrow(() -> window.command(TuinkCommand.MENU_FILE));
            assertTrue(window.menu.isOpen(), "Ready captured search must retain ordinary window commands");
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            assertFalse(window.menu.isOpen());
            assertSame(partial, window.active().uiState().partialView);
            assertSame(scope, partial.search.scope(), "Opening a menu must not widen the captured search");
            assertEquals(hit, partial.search.selected());
            assertEquals("ROW", partial.query.text());
            assertFalse(window.active().state().isDirty());

            window.command(TuinkCommand.SEARCH_CLOSE);
            assertNull(window.active().uiState().partialView);
            window.event(new TextInput("edit after menu"));
            assertTrue(window.active().state().isDirty());
        }
    }

    @Test void closingEarlySearchLeavesTheOpeningOperationAliveAndAdmitsAnEditableDocument() throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(directory, false, List.of("original document"), jobs::add);
             var controlled = new ControlledOpen(directory.resolve("close-early-search.txt"), false)) {
            window.controller.openInitialPath(controlled.path, controlled.prepared);
            controlled.start(jobs.removeFirst());
            assertTrue(controlled.entered.await(5, TimeUnit.SECONDS));
            pump(window, () -> screen(window).contains("ROW0000|"));
            window.command(TuinkCommand.SEARCH_OPEN);
            window.event(new TextInput("ROW"));
            pump(window, () -> screen(window).contains("Найдено: 2200 · частично"));
            window.command(TuinkCommand.SEARCH_CLOSE);
            assertTrue(window.documentIo.busy());
            assertFalse(controlled.prepared.cancelled());
            assertTrue(screen(window).contains("ROW0000|"));
            controlled.finish();
            pump(window, () -> !window.documentIo.busy());
            assertNull(window.active().uiState().partialView);
            window.event(new TextInput("editable after opening"));
            assertTrue(window.active().state().isDirty());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void readOnlySearchRoutesPasteOnceRejectsTruncationAndLeavesMenuInputToTheMenu(boolean logMode) throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(directory, false, List.of("original document"), jobs::add, false);
             var controlled = new ControlledOpen(directory.resolve(logMode ? "query-routing.log" : "query-routing.txt"), logMode)) {
            window.controller.openInitialPath(controlled.path, controlled.prepared);
            controlled.start(jobs.removeFirst());
            assertTrue(controlled.entered.await(5, TimeUnit.SECONDS));
            pump(window, () -> logMode ? window.selected().uiState().log != null && screen(window).contains("ROW4999|")
                : screen(window).contains("ROW0000|"));
            window.command(TuinkCommand.SEARCH_OPEN);
            window.event(new PasteEvent("ROW"));
            pump(window, () -> screen(window).contains("Найдено:"));
            window.event(new PasteEvent("MUST_NOT_APPEAR", true));
            window.command(TuinkCommand.MENU_FILE);
            assertTrue(window.menu.isOpen());
            window.event(new TextInput("MENU_ONLY"));
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            assertFalse(window.menu.isOpen());
            controlled.finish();
            pump(window, () -> !window.documentIo.busy());
            if (logMode) {
                var log = window.selected().uiState().log;
                assertNotNull(log);
                assertEquals("ROW", log.query.text());
                window.command(TuinkCommand.SEARCH_CLOSE);
                assertSame(log, window.selected().uiState().log);
                assertFalse(log.searchOpen);
            } else {
                var partial = window.active().uiState().partialView;
                assertNotNull(partial);
                assertEquals("ROW", partial.query.text());
                assertTrue(screen(window).contains("Файл готов"));
                window.command(TuinkCommand.SEARCH_CLOSE);
                assertNull(window.active().uiState().partialView);
            }
            assertFalse(window.active().state().isDirty());
            assertEquals(0, controlled.writes.get());
        }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true})
    void readOnlyBodyPointerTakesFocusFromTheSidebarWithoutEditingTheDocument(boolean logMode) throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(directory, false, List.of("original document"), jobs::add, false);
             var controlled = new ControlledOpen(directory.resolve(logMode ? "pointer-focus.log" : "pointer-focus.txt"), logMode)) {
            window.ui.project.open(directory);
            window.controller.openInitialPath(controlled.path, controlled.prepared);
            controlled.start(jobs.removeFirst());
            assertTrue(controlled.entered.await(5, TimeUnit.SECONDS));
            pump(window, () -> logMode ? window.selected().uiState().log != null && screen(window).contains("ROW4999|")
                : screen(window).contains("ROW0000|"));
            window.command(TuinkCommand.EXPLORER_FOCUS);
            assertTrue(window.ui.sidebar.focused);
            int row = IntStream.range(0, window.height).filter(value -> window.screenRow(value).contains("ROW")).findFirst().orElseThrow();
            int column = window.screenRow(row).indexOf("ROW") + 4;
            window.pointer(PointerEvent.Kind.PRESS, row, column);
            window.pointer(PointerEvent.Kind.RELEASE, row, column);
            assertFalse(window.ui.sidebar.focused, "the clicked range view owns its input after a body press");
            assertFalse(window.active().state().isDirty());
            if (logMode) assertFalse(window.selected().uiState().log.view.following());
            assertEquals(0, controlled.writes.get());
        }
    }

    private static List<Integer> visibleSourceRows(EditorWindowFixture window) {
        var result = new ArrayList<Integer>();
        for (int row = 0; row < window.height; row++) {
            var matcher = ROW.matcher(window.screenRow(row));
            while (matcher.find()) result.add(Integer.parseInt(matcher.group(1)));
        }
        return result;
    }
    private static int firstVisibleSourceRow(EditorWindowFixture window) { return visibleSourceRows(window).getFirst(); }
    private static int rowWithGlyph(EditorWindowFixture window, int column, char glyph) {
        for (int row = 0; row < window.height; row++) {
            String line = window.screenRow(row);
            if (column < line.length() && line.charAt(column) == glyph) return row;
        }
        throw new AssertionError("No painted " + glyph + " in column " + column + "\n" + screen(window));
    }
    private static String screen(EditorWindowFixture window) {
        return IntStream.range(0, window.height).mapToObj(window::screenRow).collect(Collectors.joining("\n"));
    }
    private static void pump(EditorWindowFixture window, BooleanSupplier ready) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        do {
            window.frame();
            if (ready.getAsBoolean()) return;
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        } while (System.nanoTime() < deadline);
        fail("window did not reach its controlled range state:\n" + screen(window));
    }

    /** Only the preparation worker publishes ranges. Live poll uses a separate real file reader. */
    private static final class ControlledOpen implements AutoCloseable {
        private record Step(int prefix, CountDownLatch acknowledged) {}
        final Path path;
        final PreparedDocumentOpen prepared;
        final CountDownLatch entered = new CountDownLatch(1);
        final AtomicReference<DocumentOpenContext> context = new AtomicReference<>();
        final AtomicInteger writes = new AtomicInteger();
        private final BlockingQueue<Step> steps = new LinkedBlockingQueue<>();
        private final List<String> original = IntStream.range(0, 5000)
            .mapToObj(row -> "ROW%04d|prepared content".formatted(row)).toList();
        private final long[] offsets = new long[original.size() + 1];
        private final Thread owner = Thread.currentThread();
        private final DocumentResource physical;
        private Thread worker;
        private volatile boolean released;

        ControlledOpen(Path path, boolean log) throws IOException {
            this.path = path.toAbsolutePath().normalize();
            Files.writeString(this.path, String.join("\n", original));
            long bytes = 0;
            for (int row = 0; row < original.size(); row++) {
                offsets[row] = bytes;
                bytes += original.get(row).getBytes(StandardCharsets.UTF_8).length + (row + 1 < original.size() ? 1 : 0);
            }
            offsets[original.size()] = bytes;
            physical = JvmDocumentStorage.resource(this.path);
            class Storage implements DocumentStorage, LogDocumentStorage {
                @Override public DocumentLoad load(DocumentResource resource, DocumentOpenMode mode, boolean missing) {
                    throw new AssertionError("the context-aware provider is required");
                }
                @Override public DocumentLoad load(DocumentResource resource, DocumentOpenMode mode, boolean missing,
                    DocumentOpenContext context) throws IOException { workerOnly(); return prepare(context, snapshot()); }
                @Override public long size(DocumentResource resource, StorageOperation operation) throws IOException {
                    workerOnly(); operation.checkCancelled(); return Files.size(ControlledOpen.this.path);
                }
                @Override public LogTailReader openLog(DocumentResource resource, LogReadOptions options,
                    StorageOperation operation) throws IOException {
                    workerOnly();
                    LogTailReader live = ((LogDocumentStorage) physical.storage()).openLog(physical, options, operation);
                    return new LogTailReader() {
                        @Override public DocumentResource resource() { return physical; }
                        @Override public LogReadOptions options() { return options; }
                        @Override public LogFrame poll(StorageOperation operation) throws IOException {
                            workerOnly(); return live.poll(operation);
                        }
                        @Override public void preview(DocumentOpenContext context) throws IOException {
                            workerOnly(); publishInitial(context);
                        }
                        @Override public FrozenLogSnapshot freeze(StorageOperation operation) throws IOException {
                            workerOnly();
                            DocumentLoad captured = snapshot();
                            long bytes = JvmDocumentStorage.baselineOf(captured.baseline()).byteSize();
                            long generation = live.poll(operation).generation();
                            return new FrozenLogSnapshot() {
                                @Override public DocumentResource resource() { return physical; }
                                @Override public long generation() { return generation; }
                                @Override public long byteCount() { return bytes; }
                                @Override public DocumentLoad prepare(DocumentOpenMode mode, DocumentOpenContext context)
                                    throws IOException { workerOnly(); return ControlledOpen.this.prepare(context, captured); }
                                @Override public void close() { workerOnly(); }
                            };
                        }
                        @Override public DocumentLoad extend(DocumentLoad prior, DocumentOpenMode mode,
                            DocumentOpenContext context) throws IOException { workerOnly(); return live.extend(prior, mode, context); }
                        @Override public void close() throws IOException { workerOnly(); live.close(); }
                    };
                }
                @Override public SaveTarget inspect(DocumentResource resource, ResourceBinding binding) { throw new AssertionError("read-only"); }
                @Override public boolean isCurrentTarget(DocumentResource resource, ResourceBinding binding) { throw new AssertionError("read-only"); }
                @Override public SavedDocument write(DocumentSave request, SaveAuthorization authorization) {
                    writes.incrementAndGet(); throw new AssertionError("partial views cannot save");
                }
            }
            var storage = new Storage();
            var input = new DocumentResource() {
                @Override public ResourceId id() { return physical.id(); }
                @Override public String displayName() { return physical.displayName(); }
                @Override public String nameHint() { return physical.nameHint(); }
                @Override public DocumentStorage storage() { return storage; }
            };
            prepared = new PreparedDocumentOpen(input, DocumentOpenMode.DETECT, false, ResourceMode.MEMORY, 0, log);
        }

        private DocumentLoad snapshot() throws IOException {
            workerOnly();
            var loaded = physical.storage().load(physical, DocumentOpenMode.UTF_8, false);
            return DocumentLoad.fromSource(physical, ImmutableLineSources.fromStringBacked(loaded.lines()),
                loaded.metadata(), loaded.baseline(), loaded.disposition());
        }
        private void publishInitial(DocumentOpenContext context) throws IOException {
            var policy = context.previewPolicy();
            int head = Math.min(original.size(), policy.headLines()), tail = Math.min(original.size(), policy.tailLines());
            var starts = new ArrayList<Long>(tail);
            for (int row = original.size() - tail; row < original.size(); row++) starts.add(offsets[row]);
            context.publishPreview(new DocumentOpenPreview(original.subList(0, head),
                original.subList(original.size() - tail, original.size()), head < original.size(), tail < original.size(),
                "UTF-8", false, offsets[original.size()], false, false, offsets[head], starts));
        }
        private DocumentLoad prepare(DocumentOpenContext target, DocumentLoad captured) throws IOException {
            workerOnly();
            publishInitial(target);
            context.set(target);
            long revision = target.beginDecoding("UTF-8");
            entered.countDown();
            while (!released) {
                target.operation().checkCancelled();
                Step step;
                try { step = steps.poll(10, TimeUnit.MILLISECONDS); }
                catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt(); throw new IOException(interrupted);
                }
                if (step == null) continue;
                try {
                    if (step.prefix() < 0) released = true;
                    else target.publishReadyRange(new DocumentReadyRange(
                        ImmutableLineSources.fromStringBacked(original.subList(0, step.prefix())), offsets[step.prefix()],
                        offsets[original.size()], "UTF-8", 1, revision, false, offsets[step.prefix() - 1]));
                } finally { step.acknowledged().countDown(); }
            }
            target.operation().checkCancelled();
            target.publishReadyRange(new DocumentReadyRange(captured.source(), offsets[original.size()],
                offsets[original.size()], "UTF-8", 1, revision, true, offsets[original.size() - 1]));
            return captured;
        }
        private void workerOnly() { assertNotSame(owner, Thread.currentThread(), "provider operations belong to a worker"); }
        void start(Runnable read) { worker = new Thread(read, "controlled-progressive-open"); worker.start(); }
        boolean finished() { return worker == null || !worker.isAlive(); }
        void advance(int prefix) throws InterruptedException {
            var step = new Step(prefix, new CountDownLatch(1)); steps.add(step);
            assertTrue(step.acknowledged().await(5, TimeUnit.SECONDS), "preparation worker must publish its controlled prefix");
        }
        void finish() throws InterruptedException {
            if (finished()) return;
            advance(-1); worker.join(5000);
            assertFalse(worker.isAlive(), "finite controlled preparation must finish");
        }
        @Override public void close() throws InterruptedException {
            if (!finished()) {
                prepared.cancel();
                steps.add(new Step(-1, new CountDownLatch(0)));
                worker.join(5000);
                assertFalse(worker.isAlive(), "cancelled preparation must release its worker");
            }
        }
    }
}
