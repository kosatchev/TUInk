package dev.tuink.editor.storage;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.document.TextReadPendingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.ListIterator;
import java.util.Random;
import org.junit.jupiter.api.Test;

class LineSeparatorSourceContractTest {
    @Test
    void hugeProviderMetadataAndUndoRangeRecombinationDoNotReadSeparators() {
        ImmutableLineSeparatorSource source = new ImmutableLineSeparatorSource() {
            @Override public int size() { return 100_000_000; }
            @Override public String get(int index) { throw new AssertionError("Metadata operation read a separator"); }
        };
        LineSeparatorSequence original = LineSeparatorSequence.fromSource(source);
        int middle = original.size() / 2;
        LineSeparatorSequence changed = original.replace(middle, 1, LineSeparatorSequence.repeated("\r\n", 1));
        LineSeparatorSequence restored = changed.replace(middle, 1, original.subList(middle, middle + 1));
        DocumentFileMetadata before = metadata(original), after = metadata(restored);

        assertTrue(LineSeparatorSequence.providerBacked(original));
        assertTrue(LineSeparatorSequence.sameSourceRanges(original, restored));
        assertEquals(before, after);
        assertEquals(before.hashCode(), after.hashCode());
        assertTrue(before.toString().length() < 300);
        assertFalse(before.equals(metadata(changed)));
        assertFalse(metadata(changed).equals(before));
        DocumentFileMetadata ordinary = DocumentFileMetadata.canonical(StandardCharsets.UTF_8, BomKind.NONE,
            "\n", source.size() + 1);
        assertFalse(before.equals(ordinary));
        assertFalse(ordinary.equals(before));
        assertEquals(100_000_000, original.size());
        assertEquals(0, original.subList(original.size(), original.size()).size());
        assertThrows(UnsupportedOperationException.class, original::clear);
        assertThrows(UnsupportedOperationException.class, () -> original.remove("\n"));
        assertThrows(UnsupportedOperationException.class, () -> original.removeIf(value -> true));
    }

    @Test
    void providerListValuesAndHashesRemainSymmetricWithOrdinaryLists() {
        List<String> expected = List.of("\n", "\r\n", "\r", "\n");
        LineSeparatorSequence sequence = LineSeparatorSequence.fromSource(new ImmutableLineSeparatorSource() {
            @Override public int size() { return expected.size(); }
            @Override public String get(int index) { return expected.get(index); }
        });
        assertEquals(expected, sequence);
        assertEquals(sequence, expected);
        assertEquals(expected.hashCode(), sequence.hashCode());
        assertEquals(expected.subList(1, 4), sequence.subList(1, 4));
        assertEquals(expected.subList(1, 4).hashCode(), sequence.subList(1, 4).hashCode());
    }

    @Test
    void persistentMixedRunAndSourceEditsMatchAnOrdinaryListInBothDirections() {
        List<String> initial = List.of("\n", "\r\n", "\r", "\n", "\r\n", "\r", "\n");
        LineSeparatorSequence sequence = LineSeparatorSequence.fromSource(new ImmutableLineSeparatorSource() {
            @Override public int size() { return initial.size(); }
            @Override public String get(int index) { return initial.get(index); }
        });
        ArrayList<String> expected = new ArrayList<>(initial);
        Random random = new Random(0x5e0a7);
        for (int step = 0; step < 500; step++) {
            LineSeparatorSequence before = sequence;
            List<String> previous = List.copyOf(expected);
            int index = random.nextInt(expected.size() + 1);
            int removed = random.nextInt(expected.size() - index + 1);
            String separator = initial.get(random.nextInt(initial.size()));
            int inserted = random.nextInt(8);
            sequence = sequence.replace(index, removed, LineSeparatorSequence.repeated(separator, inserted));
            expected.subList(index, index + removed).clear();
            expected.addAll(index, Collections.nCopies(inserted, separator));
            assertEquals(expected, sequence);
            assertEquals(sequence, expected);
            assertEquals(expected.hashCode(), sequence.hashCode());
            assertEquals(previous, before, "Earlier immutable roots must stay exact");
            ListIterator<String> reverse = sequence.listIterator(sequence.size());
            for (int line = expected.size() - 1; line >= 0; line--) assertEquals(expected.get(line), reverse.previous());
            assertFalse(reverse.hasPrevious());
        }
    }

    @Test
    void aPendingIteratorDoesNotAdvanceAndWorkerReadUsesItsExplicitOperation() throws Exception {
        boolean[] resident = {false};
        LineSeparatorSequence sequence = LineSeparatorSequence.fromSource(new ImmutableLineSeparatorSource() {
            @Override public int size() { return 2; }
            @Override public String get(int index) {
                if (!resident[0]) throw new TextReadPendingException(operation -> {
                    operation.checkCancelled();
                    resident[0] = true;
                });
                return index == 0 ? "\r\n" : "\n";
            }
        });
        ListIterator<String> values = sequence.listIterator();
        assertThrows(TextReadPendingException.class, values::next);
        assertEquals(0, values.nextIndex());
        assertEquals("\r\n", LineSeparatorSequence.read(sequence, 0, StorageOperation.untracked()));
        assertEquals("\r\n", values.next());
        assertEquals("\n", values.next());
        assertEquals("\n", values.previous());
        assertEquals("\r\n", values.previous());
    }

    @Test
    void repeatedRunHashesMatchTheListContractWithoutExpandingRuns() {
        for (String separator : List.of("\n", "\r", "\r\n")) {
            for (int count : new int[] {0, 1, 2, 3, 7, 31, 32, 63, 64, 127, 128, 9999}) {
                LineSeparatorSequence sequence = LineSeparatorSequence.repeated(separator, count);
                assertEquals(Collections.nCopies(count, separator).hashCode(), sequence.hashCode());
            }
        }
    }

    private static DocumentFileMetadata metadata(List<String> separators) {
        return new DocumentFileMetadata(StandardCharsets.UTF_8, BomKind.NONE, "\n", separators);
    }
}
