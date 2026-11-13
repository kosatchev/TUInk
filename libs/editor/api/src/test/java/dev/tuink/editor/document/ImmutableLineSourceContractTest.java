package dev.tuink.editor.document;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.storage.DocumentFileMetadata;
import dev.tuink.editor.storage.DocumentLoad;
import dev.tuink.editor.storage.DocumentResource;
import dev.tuink.editor.storage.DocumentSave;
import dev.tuink.editor.storage.DocumentStorage;
import dev.tuink.editor.storage.BomKind;
import dev.tuink.editor.storage.ImmutableLineSeparatorSource;
import dev.tuink.editor.storage.LineSeparatorSequence;
import dev.tuink.editor.storage.ResourceId;
import dev.tuink.editor.storage.SaveDisposition;
import dev.tuink.editor.storage.StorageOperation;
import java.io.InterruptedIOException;
import java.util.ArrayList;
import java.util.List;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class ImmutableLineSourceContractTest {
    private static final DocumentId ID = new DocumentId("source");

    @Test
    void detachedTextReadsNeedOnlyTheDocumentCancellationCapability() throws Exception {
        boolean[] cancelled = {false};
        long[] progress = {0};
        TextReadOperation operation = new TextReadOperation() {
            @Override public boolean cancelled() { return cancelled[0]; }
            @Override public void checkCancelled() throws InterruptedIOException {
                if (cancelled()) throw new InterruptedIOException("cancelled text read");
            }
            @Override public void progress(long completed, long total) throws InterruptedIOException {
                checkCancelled(); progress[0] = completed;
            }
        };
        ImmutableLineSource source = new ImmutableLineSource() {
            @Override public int lineCount() { return 2; }
            @Override public ImmutableText lineText(int line) { throw new AssertionError("worker read used owner port"); }
            @Override public ImmutableText readLine(int line, TextReadOperation read) throws InterruptedIOException {
                assertSame(operation, read);
                read.checkCancelled(); read.progress(65_536, 131_072);
                return ImmutableText.of(line == 0 ? "first" : "second");
            }
        };
        assertEquals("second", ImmutableLineSources.readLine(ImmutableLineSources.slice(source, 1, 2), 0, operation).toString());
        assertEquals("first", DocumentSnapshot.fromSource(ID, 0, source).forRead(operation).line(0));
        assertEquals(65_536, progress[0]);
        cancelled[0] = true;
        assertThrows(InterruptedIOException.class, () -> ImmutableLineSources.readLine(source, 0, operation));
    }

    @Test
    void hundredMillionLineCapturesAndObjectMethodsNeverVisitTheSource() {
        ImmutableLineSource source = nonresident(100_000_000, new Object());
        DocumentSnapshot first = DocumentSnapshot.fromSource(ID, 5, source);
        DocumentSnapshot second = DocumentSnapshot.fromSource(ID, 5, source);
        DocumentFileMetadata metadata = new DocumentFileMetadata(StandardCharsets.UTF_8, BomKind.NONE, "\n",
            LineSeparatorSequence.fromSource(new ImmutableLineSeparatorSource() {
                @Override public int size() { return source.lineCount() - 1; }
                @Override public String get(int index) { throw new AssertionError("Object methods read a separator"); }
            }));
        DocumentLoad load = DocumentLoad.fromSource(RESOURCE, source, metadata, null, SaveDisposition.CREATE_NEW);
        DocumentSave save = DocumentSave.fromSource(RESOURCE, source, metadata, null, SaveDisposition.CREATE_NEW);

        assertEquals(first, second);
        assertEquals(first.hashCode(), second.hashCode());
        assertEquals(load, DocumentLoad.fromSource(RESOURCE, source, metadata, null, SaveDisposition.CREATE_NEW));
        assertEquals(save, DocumentSave.fromSource(RESOURCE, source, metadata, null, SaveDisposition.CREATE_NEW));
        assertTrue(first.toString().length() < 200);
        assertTrue(load.toString().length() < 200);
        assertTrue(save.toString().length() < 200);
        assertDoesNotThrow(load::hashCode);
        assertDoesNotThrow(save::hashCode);
        assertSame(source, first.source());
        assertSame(source, load.source());
        assertSame(source, save.source());
        assertSame(source, ImmutableLineSources.sourceOfStrings(load.lines()));
        assertSame(source, ImmutableLineSources.sourceOfImmutableLines(save.lines()));
        assertEquals(100_000_000, first.lines().size());
        assertEquals(8, first.lines().subList(100, 108).size());
        assertThrows(UnsupportedOperationException.class, () -> first.lines().clear());
        assertThrows(UnsupportedOperationException.class, () -> first.lines().remove("missing"));
        assertThrows(UnsupportedOperationException.class, () -> first.lines().removeIf(value -> true));
        assertThrows(UnsupportedOperationException.class, () -> first.lines().sort(null));
        assertThrows(UnsupportedOperationException.class, () -> first.lines().subList(3, 3).clear());
        assertSame(source, ImmutableLineSources.slice(source, 0, source.lineCount()));
        assertEquals(0, ImmutableLineSources.slice(source, source.lineCount(), source.lineCount()).lineCount());
        assertThrows(IllegalArgumentException.class,
            () -> DocumentSnapshot.fromSource(ID, 0, ImmutableLineSources.slice(source, 2, 2)));
    }

    @Test
    void pendingReadIsStacklessAndOnlyItsExplicitWorkerWorkMakesTheLineResident() throws Exception {
        boolean[] resident = {false};
        int[] reads = {0};
        ImmutableLineSource source = new ImmutableLineSource() {
            @Override public int lineCount() { return 1; }
            @Override public ImmutableText lineText(int line) {
                if (!resident[0]) throw new TextReadPendingException(operation -> {
                    operation.checkCancelled();
                    reads[0]++;
                    resident[0] = true;
                });
                return ImmutableText.of("A😀B");
            }
        };
        DocumentSnapshot snapshot = DocumentSnapshot.fromSource(ID, 0, source);
        TextReadPendingException pending = assertThrows(TextReadPendingException.class, () -> snapshot.lineText(0));
        assertEquals(0, pending.getStackTrace().length);
        assertEquals(0, reads[0]);
        StorageOperation cancelled = StorageOperation.untracked();
        cancelled.requestCancellation();
        assertThrows(InterruptedIOException.class, () -> source.readLine(0, cancelled));
        assertEquals(0, reads[0]);

        assertEquals("A😀B", ImmutableLineSources.readLine(source, 0, StorageOperation.untracked()).toString());
        assertEquals(1, reads[0]);
        assertTrue(snapshot.isCodePointBoundary(new TextPosition(0, 3)));
        assertFalse(snapshot.isCodePointBoundary(new TextPosition(0, 2)));
    }

    @Test
    void genericListAdaptersKeepValueEqualityAndHashingInBothDirections() {
        ImmutableLineSource source = new ImmutableLineSource() {
            @Override public int lineCount() { return 2; }
            @Override public ImmutableText lineText(int line) { return ImmutableText.of(line == 0 ? "one" : "two"); }
        };
        List<String> strings = ImmutableLineSources.strings(source);
        List<String> expected = new ArrayList<>(List.of("one", "two"));
        assertEquals(expected, strings);
        assertEquals(strings, expected);
        assertEquals(expected.hashCode(), strings.hashCode());
        List<ImmutableText> texts = ImmutableLineSources.immutableLines(source);
        List<ImmutableText> values = List.of(ImmutableText.of("one"), ImmutableText.of("two"));
        assertEquals(values, texts);
        assertEquals(texts, values);
        assertEquals(values.hashCode(), texts.hashCode());
        assertThrows(UnsupportedOperationException.class, () -> strings.set(0, "changed"));
        assertThrows(UnsupportedOperationException.class, () -> texts.add(ImmutableText.of("changed")));
        assertNull(ImmutableLineSources.sourceOfStrings(expected));
    }

    @Test
    void importedListsAreDefensivelyCopiedAndSnapshotEqualityFamiliesAreSymmetric() {
        List<String> values = new ArrayList<>(List.of("original"));
        DocumentSnapshot original = new DocumentSnapshot(ID, 3, values);
        values.set(0, "mutated");
        DocumentSnapshot equal = new DocumentSnapshot(ID, 3, List.of("original"));
        assertEquals("original", original.line(0));
        assertEquals(original, equal);
        assertEquals(original.hashCode(), equal.hashCode());
        ImmutableLineSource provider = nonresident(1, original.source().contentIdentity());
        DocumentSnapshot external = DocumentSnapshot.fromSource(ID, 3, provider);
        assertFalse(original.equals(external));
        assertFalse(external.equals(original));
        assertFalse(equal.equals(external));
        assertFalse(external.equals(equal));
        assertEquals(external, DocumentSnapshot.fromSource(ID, 3, nonresident(1, provider.contentIdentity())));
        assertNotEquals(original, new DocumentSnapshot(ID, 3, List.of("other")));
        assertThrows(IllegalArgumentException.class, () -> new DocumentSnapshot(ID, 0, List.of("bad\uD800")));
        assertThrows(IllegalArgumentException.class, () -> new DocumentSnapshot(ID, 0, List.of("one\ntwo")));
    }

    private static ImmutableLineSource nonresident(int count, Object identity) {
        return new ImmutableLineSource() {
            @Override public int lineCount() { return count; }
            @Override public Object contentIdentity() { return identity; }
            @Override public ImmutableText lineText(int line) { throw new AssertionError("Capture/object methods read a line"); }
        };
    }

    private record Id(String value) implements ResourceId {
        @Override public String provider() { return "test"; }
    }
    private static final DocumentResource RESOURCE = new DocumentResource() {
        @Override public ResourceId id() { return new Id("file"); }
        @Override public String displayName() { return "file"; }
        @Override public String nameHint() { return "file"; }
        @Override public DocumentStorage storage() { throw new AssertionError("Text capture accessed storage"); }
    };
}
