package dev.tuink.editor.document;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import org.junit.jupiter.api.Test;

class ImmutableTextTest {
    private static final DocumentId DOCUMENT = new DocumentId("shared-blocks");

    @Test
    void importingAndReadingManyShortLinesRetainsNoTreeNodes() {
        ImmutableText.Work before = ImmutableText.work();
        List<ImmutableText> lines = new ArrayList<>();
        for (int index = 0; index < 10_000; index++) {
            String source = "record " + index + " e\u0301 😀";
            ImmutableText line = ImmutableText.of(source);
            assertSame(source, line.toString());
            assertEquals(source.charAt(source.length() - 1), line.charAt(line.length() - 1));
            assertEquals(0, line.retainedNodes());
            assertTrue(line.isWellFormedUtf16());
            assertFalse(line.containsLineSeparator());
            lines.add(line);
        }
        DocumentSnapshot snapshot = DocumentSnapshot.fromImmutableLines(DOCUMENT, 0, lines);
        assertEquals(10_000, snapshot.lineCount());
        assertEquals(before.allocatedNodes(), ImmutableText.work().allocatedNodes());
        assertEquals(before.materializedCodeUnits(), ImmutableText.work().materializedCodeUnits());
    }

    @Test
    void flatValuesKeepValidationHashAndCopiesCorrectWithoutTreeStorage() {
        for (String source : List.of("", "plain", "\t", "\uD83D", "\uDE00", "e\u0301😀\r\n")) {
            ImmutableText text = ImmutableText.of(new String(source));
            assertEquals(source.length(), text.length());
            assertEquals(source.isEmpty(), text.isEmpty());
            assertEquals(source.hashCode(), text.hashCode());
            assertEquals(isWellFormed(source), text.isWellFormedUtf16());
            assertEquals(source.indexOf('\r') >= 0 || source.indexOf('\n') >= 0, text.containsLineSeparator());
            assertEquals(source.chars().allMatch(ch -> ch >= 0x20 && ch <= 0x7e), text.simpleAscii());
            char[] copied = new char[source.length() + 2];
            text.getChars(0, text.length(), copied, 1);
            assertEquals(source, new String(copied, 1, source.length()));
            for (int start = 0; start <= source.length(); start++) {
                assertEquals(source.substring(start), text.subSequence(start, text.length()).toString());
                assertEquals(source.substring(start), text.sliceString(start, text.length()));
            }
            assertThrows(IndexOutOfBoundsException.class, () -> text.charAt(-1));
            assertThrows(IndexOutOfBoundsException.class, () -> text.charAt(text.length()));
        }
        ImmutableText first = ImmutableText.of("Aa");
        ImmutableText collision = ImmutableText.of("BB");
        assertEquals(first.hashCode(), collision.hashCode());
        assertNotEquals(first, collision);
        assertEquals(first, ImmutableText.of(new String("Aa")));
    }

    @Test
    void boundaryLengthsKeepValidationAndCharSequenceBoundsThroughLeafCompaction() {
        for (int length : new int[]{0, 1, ImmutableText.BLOCK_SIZE, ImmutableText.BLOCK_SIZE + 1}) {
            for (String source : List.of("a".repeat(length),
                    length == 0 ? "" : "a".repeat(length - 1) + "\r",
                    length == 0 ? "" : "a".repeat(length - 1) + "\uD83D")) {
                ImmutableText text = ImmutableText.of(new String(source));
                assertEquals(length, text.length());
                assertEquals(source.hashCode(), text.hashCode());
                assertEquals(length == 0, text.isEmpty());
                assertEquals(source.chars().allMatch(ch -> ch >= 0x20 && ch <= 0x7e), text.simpleAscii());
                assertEquals(isWellFormed(source), text.isWellFormedUtf16());
                assertEquals(source.indexOf('\r') >= 0, text.containsLineSeparator());
                if (length > 0) assertEquals(source.charAt(length - 1), text.charAt(length - 1));
                assertThrows(IndexOutOfBoundsException.class, () -> text.charAt(-1));
                assertThrows(IndexOutOfBoundsException.class, () -> text.charAt(length));
            }
        }

        ImmutableText flat = ImmutableText.of("a".repeat(ImmutableText.BLOCK_SIZE));
        ImmutableText tree = flat.replace(flat.length(), flat.length(), "\n");
        assertEquals(ImmutableText.BLOCK_SIZE + 1, tree.length());
        assertEquals((flat.toString() + "\n").hashCode(), tree.hashCode());
        assertTrue(tree.retainedNodes() > 0);
        assertTrue(tree.containsLineSeparator());
        assertFalse(tree.simpleAscii());
        ImmutableText compact = tree.subSequence(0, ImmutableText.BLOCK_SIZE);
        assertEquals(ImmutableText.BLOCK_SIZE, compact.length());
        assertEquals(0, compact.retainedNodes());
        assertTrue(compact.simpleAscii());
        assertTrue(compact.isWellFormedUtf16());
        assertFalse(compact.containsLineSeparator());
        assertEquals(flat, compact);
        assertEquals(flat.hashCode(), compact.hashCode());
        assertThrows(IndexOutOfBoundsException.class, () -> compact.charAt(compact.length()));
    }

    @Test
    void editsPromoteAndCompactAtBlockBoundaryWhileEarlierVersionsStayImmutable() {
        String source = "x".repeat(ImmutableText.BLOCK_SIZE - 2) + "😀";
        ImmutableText flat = ImmutableText.of(source);
        ImmutableText tree = flat.replace(ImmutableText.BLOCK_SIZE - 1, ImmutableText.BLOCK_SIZE - 1, "y");
        assertTrue(tree.retainedNodes() > 0);
        assertFalse(tree.isWellFormedUtf16());
        assertEquals(source, flat.toString());
        assertEquals(0, flat.retainedNodes());

        ImmutableText compact = tree.replace(ImmutableText.BLOCK_SIZE - 1, ImmutableText.BLOCK_SIZE, "");
        assertEquals(source, compact.toString());
        assertTrue(compact.isWellFormedUtf16());
        assertEquals(0, compact.retainedNodes());
        assertEquals(tree.identity(), compact.edit().sourceIdentity());
        assertEquals(source.substring(0, source.length() - 1) + "y" + source.substring(source.length() - 1),
            tree.toString());
        assertSame(flat, flat.subSequence(0, flat.length()));
        assertSame(flat, flat.replace(3, 3, ""));
    }

    @Test
    void randomShortEditsKeepSummariesAndContentEquivalentToStrings() {
        Random random = new Random(7508);
        String expected = "abcdefgh".repeat(90);
        ImmutableText text = ImmutableText.of(expected);
        String[] inserts = {"", "x", "\n", "\r", "😀", "\uD83D", "\uDE00", "e\u0301"};
        for (int iteration = 0; iteration < 800; iteration++) {
            int start = random.nextInt(expected.length() + 1);
            int end = Math.min(expected.length(), start + random.nextInt(7));
            String insertion = inserts[random.nextInt(inserts.length)];
            expected = expected.substring(0, start) + insertion + expected.substring(end);
            text = text.replace(start, end, insertion);
            assertEquals(expected, text.toString());
            assertEquals(expected.hashCode(), text.hashCode());
            assertEquals(isWellFormed(expected), text.isWellFormedUtf16());
            assertEquals(expected.indexOf('\n') >= 0 || expected.indexOf('\r') >= 0, text.containsLineSeparator());
            assertEquals(0, text.retainedNodes());
        }
    }

    @Test
    void snapshotsShareEditedBlocksWithoutMaterializingOrValidatingTheWholeLineAgain() {
        ImmutableText original = ImmutableText.of("a".repeat(1_000_000));
        ImmutableText edited = original.replace(500_000, 500_001, "😀");
        ImmutableText.Work before = ImmutableText.work();

        DocumentSnapshot snapshot = DocumentSnapshot.fromImmutableLines(DOCUMENT, 1, List.of(edited));
        assertSame(edited, snapshot.lineText(0));
        assertTrue(snapshot.contains(new TextPosition(0, 1_000_001)));
        assertTrue(snapshot.isCodePointBoundary(new TextPosition(0, 500_000)));
        assertFalse(snapshot.isCodePointBoundary(new TextPosition(0, 500_001)));
        assertEquals('a', snapshot.lineText(0).charAt(800_000));
        ImmutableText next = edited.replace(0, 1, "z");
        assertEquals('a', snapshot.lineText(0).charAt(0));
        assertEquals('z', next.charAt(0));
        assertEquals(before.materializedCodeUnits(), ImmutableText.work().materializedCodeUnits());
    }

    @Test
    void utf16ValidationCombinesPairsAcrossBlockBoundariesAndTracksLaterSplits() {
        ImmutableText left = ImmutableText.of("a".repeat(2_047) + "\uD83D");
        ImmutableText right = ImmutableText.of("\uDE00" + "b".repeat(2_047));
        assertFalse(left.isWellFormedUtf16());
        assertFalse(right.isWellFormedUtf16());
        ImmutableText joined = left.replace(left.length(), left.length(), right);
        assertTrue(joined.isWellFormedUtf16());
        assertDoesNotThrow(() -> DocumentSnapshot.fromImmutableLines(DOCUMENT, 0, List.of(joined)));

        ImmutableText split = joined.replace(2_048, 2_049, "");
        assertFalse(split.isWellFormedUtf16());
        assertThrows(IllegalArgumentException.class,
            () -> DocumentSnapshot.fromImmutableLines(DOCUMENT, 1, List.of(split)));
        assertTrue(joined.isWellFormedUtf16());
    }

    @Test
    void importsCopyMutableTextAndSnapshotLineLists() {
        StringBuilder source = new StringBuilder("first");
        ImmutableText text = ImmutableText.of(source);
        List<ImmutableText> lines = new ArrayList<>(List.of(text));
        DocumentSnapshot snapshot = DocumentSnapshot.fromImmutableLines(DOCUMENT, 0, lines);
        source.setCharAt(0, 'X');
        lines.set(0, ImmutableText.of("other"));
        assertEquals("first", snapshot.line(0));
        assertThrows(UnsupportedOperationException.class, () -> snapshot.lines().set(0, "mutated"));
    }

    @Test
    void cachedValidationMatchesFullValidationAfterPersistentEdits() {
        Random random = new Random(44);
        String expected = "abc".repeat(3_000);
        ImmutableText text = ImmutableText.of(expected);
        String[] inserts = {"", "x", "\n", "\r", "😀", "\uD83D", "\uDE00", "e\u0301"};
        for (int iteration = 0; iteration < 600; iteration++) {
            int start = random.nextInt(expected.length() + 1);
            int end = Math.min(expected.length(), start + random.nextInt(7));
            String insertion = inserts[random.nextInt(inserts.length)];
            expected = expected.substring(0, start) + insertion + expected.substring(end);
            text = text.replace(start, end, insertion);
            assertEquals(isWellFormed(expected), text.isWellFormedUtf16(), "edit " + iteration);
            assertEquals(expected.indexOf('\n') >= 0 || expected.indexOf('\r') >= 0,
                text.containsLineSeparator(), "edit " + iteration);
            assertEquals(expected, text.toString());
        }
    }

    private static boolean isWellFormed(String text) {
        for (int index = 0; index < text.length(); index++) {
            char current = text.charAt(index);
            if (Character.isHighSurrogate(current)) {
                if (++index == text.length() || !Character.isLowSurrogate(text.charAt(index))) return false;
            } else if (Character.isLowSurrogate(current)) return false;
        }
        return true;
    }
}
