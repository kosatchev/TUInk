package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuiframe.geometry.Rect;
import dev.tuink.core.DocumentCodec;
import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.document.TextPosition;
import dev.tuink.editor.storage.BomKind;
import dev.tuink.editor.storage.DocumentFileMetadata;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.FrozenDocumentSource;
import dev.tuink.editor.storage.ResourceBinding;
import dev.tuink.markdown.MarkdownBlock;
import dev.tuink.markdown.MarkdownDocument;
import dev.tuink.markdown.MarkdownSource;
import dev.tuink.markdown.commonmark.CommonmarkMarkdownParser;
import dev.tuink.notes.NoteDocument;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;

class NotesPreviewPolicyTest {
    private static final Rect BOUNDS = new Rect(0, 1, 48, 12);
    private static final List<String> LINES = List.of("---", "title: '😀 Metadata secret'", "tags: [Разработка]", "---", "",
        "# Visible heading", "", "Body 😀 **bold** [link](target.md)", "");

    @Test void hidesOnlyTheFrontmatterAndPreservesFullSourceCoordinatesAndTheRawSaveEnvelope() throws Exception {
        var input = envelope();
        var parserInput = new AtomicReference<DocumentSnapshot>();
        var parser = new CommonmarkMarkdownParser();
        try (var service = new MarkdownPreviewService((snapshot, limits, control) -> {
            parserInput.set(snapshot); return parser.parse(snapshot, limits, control);
        }, () -> {}); var state = new MarkdownPreviewState()) {
            state.notesBodyOnly(true);
            accept(state, input, service);
            String projection = state.result.document().projection().text();
            assertTrue(projection.contains("Visible heading")); assertTrue(projection.contains("Body 😀"));
            assertFalse(projection.contains("Metadata secret")); assertFalse(projection.contains("Разработка"));
            assertEquals(LINES.size(), parserInput.get().lineCount());
            for (int line = 0; line < LINES.size(); line++) {
                assertEquals(input.text().lineText(line).length(), parserInput.get().lineText(line).length());
                if (line < 4) assertTrue(parserInput.get().line(line).isBlank());
                else assertSame(input.text().lineText(line), parserInput.get().lineText(line));
            }
            var heading = assertInstanceOf(MarkdownBlock.Heading.class, state.result.document().blocks().getFirst());
            assertEquals(new TextPosition(5, 0), heading.source().start());
            var body = state.result.document().projection().sourceAt(projection.indexOf("Body 😀"));
            assertEquals(new TextPosition(7, 0), body.start());
            assertEquals(String.join("\n", LINES).indexOf("Body 😀"), absolute(input.text(), body.start()),
                "Astral characters in hidden metadata must retain their two UTF-16 units in absolute source offsets");
            assertTrue(MarkdownSource.text(input.text(), body).startsWith("Body 😀"));

            assertSame(input, state.sourceForFreeze());
            assertSame(input, state.acceptedEnvelope());
            assertSame(input.metadata(), state.sourceForFreeze().metadata());
            var saved = new ByteArrayOutputStream();
            DocumentCodec.write(saved, state.sourceForFreeze().text().lines(), state.sourceForFreeze().metadata());
            var decoded = DocumentCodec.read(new ByteArrayInputStream(saved.toByteArray()), DocumentOpenMode.DETECT,
                new DocumentCodec.LoadLimits(1_000_000, 8_000_000), "raw note");
            assertEquals(LINES, decoded.lines());
            assertEquals(BomKind.UTF_16_LE, decoded.metadata().bomKind());
            assertEquals("\r\n", decoded.metadata().defaultLineSeparator());

            state.notesBodyOnly(false);
            assertFalse(state.ready()); assertNull(state.result);
            assertSame(input, state.sourceForFreeze());
            state.refresh(input, 1, BOUNDS, service);
            finish(state, input);
            assertTrue(state.result.document().projection().text().contains("Metadata secret"));
        }
    }

    @Test void modelAndLayoutSharingKeepTheBodyPolicyInTheirIdentity() throws Exception {
        var calls = new AtomicInteger(); var parser = new CommonmarkMarkdownParser(); var snapshot = envelope().text();
        try (var service = new MarkdownPreviewService((input, limits, control) -> {
            calls.incrementAndGet(); return parser.parse(input, limits, control);
        }, () -> {})) {
            var body = service.submit(snapshot, 40, true).get(3, TimeUnit.SECONDS);
            var raw = service.submit(snapshot, 40, false).get(3, TimeUnit.SECONDS);
            assertFalse(body.document().projection().text().contains("Metadata secret"));
            assertTrue(raw.document().projection().text().contains("Metadata secret"));
            assertEquals(2, calls.get());
            assertSame(body.document(), service.submit(snapshot, 20, true).get(3, TimeUnit.SECONDS).document());
            assertSame(raw.document(), service.submit(snapshot, 20, false).get(3, TimeUnit.SECONDS).document());
            assertEquals(2, calls.get(), "Resizing may share a model only within the same content policy");
        }
    }

    static Stream<String> unhiddenSources() {
        return Stream.of("---\ntitle: [broken\n---\n# Body", "---\ntitle: unclosed\n# Body",
            "---\ntitle: " + "x".repeat(NoteDocument.MAX_FRONTMATTER_UNITS + 1) + "\n---\n# Body",
            "# Ordinary\n---\ntitle: later in the body\n---");
    }

    @ParameterizedTest
    @MethodSource("unhiddenSources")
    void malformedUnclosedOversizeAndNonInitialFrontmatterArePassedToTheParserUnchanged(String raw) throws Exception {
        var snapshot = new DocumentSnapshot(new DocumentId("unhidden"), 0, List.of(raw.split("\n", -1)));
        var seen = new AtomicReference<DocumentSnapshot>();
        try (var service = new MarkdownPreviewService((input, limits, control) -> {
            seen.set(input); return new MarkdownDocument(input.documentId(), input.revision(), List.of(), List.of());
        }, () -> {})) {
            service.submit(snapshot, 30, true).get(3, TimeUnit.SECONDS);
            assertSame(snapshot, seen.get());
            assertEquals(raw, String.join("\n", seen.get().lines()));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void changingThePolicyRevokesAnUncooperativeOldRenderAndKeepsTheFullFrozenSource(boolean initialBodyOnly) throws Exception {
        var started = new CountDownLatch(1); var release = new CountDownLatch(1); var calls = new AtomicInteger();
        var parser = new CommonmarkMarkdownParser(); var input = envelope();
        try (var service = new MarkdownPreviewService((snapshot, limits, control) -> {
            if (calls.incrementAndGet() == 1) {
                started.countDown();
                // Deliberately emulate a provider returning after cancellation, rather than relying on a cooperative parser.
                while (true) {
                    try {
                        if (!release.await(3, TimeUnit.SECONDS)) throw new AssertionError("Policy race gate timed out");
                        break;
                    }
                    catch (InterruptedException ignored) { /* The publication owner must still reject this old result. */ }
                }
            }
            return parser.parse(snapshot, limits, () -> false);
        }, () -> {}); var state = new MarkdownPreviewState()) {
            state.notesBodyOnly(initialBodyOnly);
            assertTrue(state.activate(input, 1, BOUNDS, service));
            assertTrue(started.await(3, TimeUnit.SECONDS));
            var retired = state.pending; var oldRequest = state.request;
            state.notesBodyOnly(!initialBodyOnly);
            assertTrue(retired.isCancelled()); assertNull(state.pending); assertFalse(state.ready());
            assertFalse(state.coordinator.accepts(oldRequest, input.text().documentId(), input.text().revision()));
            assertSame(input, state.sourceForFreeze());
            state.refresh(input, 1, BOUNDS, service);
            release.countDown();
            finish(state, input);
            assertEquals(initialBodyOnly, state.result.document().projection().text().contains("Metadata secret"));
            assertSame(input, state.sourceForFreeze());
            assertEquals(LINES, state.sourceForFreeze().text().lines());
            assertEquals(2, calls.get());
        } finally { release.countDown(); }
    }

    private static FrozenDocumentSource envelope() {
        var text = new DocumentSnapshot(new DocumentId("notes-preview"), 0, LINES);
        var metadata = DocumentFileMetadata.canonical(StandardCharsets.UTF_16LE, BomKind.UTF_16_LE, "\r\n", LINES.size());
        return new FrozenDocumentSource(text, metadata, ResourceBinding.unbound(), DocumentOpenMode.UTF_16LE);
    }
    private static int absolute(DocumentSnapshot source, TextPosition position) {
        int offset = position.utf16Offset();
        for (int line = 0; line < position.line(); line++) offset += source.lineText(line).length() + 1;
        return offset;
    }
    private static void accept(MarkdownPreviewState state, FrozenDocumentSource source, MarkdownPreviewService service) throws Exception {
        assertTrue(state.activate(source, 1, BOUNDS, service)); finish(state, source);
    }
    private static void finish(MarkdownPreviewState state, FrozenDocumentSource source) throws Exception {
        assertNotNull(state.pending); state.pending.get(3, TimeUnit.SECONDS);
        assertTrue(state.collect(source.text().documentId(), source.text().revision())); assertTrue(state.ready());
    }
}
