package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.storage.DocumentOpenPreview;
import dev.tuink.editor.storage.DocumentReadyRange;
import dev.tuink.editor.storage.log.LogFrame;
import java.util.List;
import org.junit.jupiter.api.Test;

class AvailableTextTest {
    @Test void aFallbackReadyPrefixWaitsForTheLiveWindowToUseTheSameCodec() {
        String originalHead = "я head", originalTail = "я tail";
        var legacy = java.nio.charset.Charset.forName("windows-1251");
        String fallbackHead = new String(originalHead.getBytes(java.nio.charset.StandardCharsets.UTF_8), legacy);
        String fallbackTail = new String(originalTail.getBytes(java.nio.charset.StandardCharsets.UTF_8), legacy);
        var preview = new DocumentOpenPreview(List.of(originalHead), List.of(originalTail), true, true,
            "UTF-8", true, 100, false, false, 10, List.of(90L));
        var ready = new DocumentReadyRange(ImmutableLineSources.fromStringBacked(
            List.of(fallbackHead, "middle", fallbackTail)), 100, 100, "windows-1251", 1, 2, true);
        var oldLive = new LogFrame(1, 1, 90, 100, 100, List.of(originalTail), false, false, false,
            LogFrame.Change.INITIAL, List.of(90L), "UTF-8");
        var coherentPreview = AvailableText.capture(preview, ready, oldLive);
        assertEquals(List.of(originalHead, originalTail), strings(coherentPreview));
        assertEquals("UTF-8", coherentPreview.encoding);
        assertEquals(10, coherentPreview.readyBytes);
        assertFalse(coherentPreview.complete);

        var alignedLive = new LogFrame(1, 2, 90, 100, 100, List.of(fallbackTail), false, false, false,
            LogFrame.Change.UNCHANGED, List.of(90L), "windows-1251");
        var full = AvailableText.capture(preview, ready, alignedLive);
        assertEquals(List.of(fallbackHead, "middle", fallbackTail), strings(full));
        assertSame(ready.source(), full.indexedPrefix);
        assertEquals("windows-1251", full.encoding);
        assertEquals(2, full.decoderRevision);
        assertTrue(full.complete);
        assertFalse(coherentPreview.sameDecoding(full));
    }

    @Test void aFallbackLiveWindowCannotReuseAnOldPreviewOrPreparedPrefix() {
        var preview = preview(List.of("old head"), List.of("old tail"), 10, 100, List.of(90L));
        var ready = ready(List.of("old prepared head"), 50, 100, false, 1);
        var fallbackLive = new LogFrame(1, 2, 180, 200, 200, List.of("new tail"), false, false, false,
            LogFrame.Change.APPEND, List.of(180L), "windows-1251");
        var text = AvailableText.capture(preview, ready, fallbackLive);
        assertEquals(0, text.headCount());
        assertEquals(List.of("new tail"), strings(text));
        assertEquals("windows-1251", text.encoding);
        assertEquals(200, text.observedBytes);
    }

    @Test void anIncompatiblePreviewTailDoesNotJoinANewReadyRangeWithoutALiveFrame() {
        var preview = preview(List.of("old head"), List.of("old tail"), 10, 100, List.of(90L));
        var ready = new DocumentReadyRange(ImmutableLineSources.fromStringBacked(List.of("new head", "new middle")),
            50, 100, "windows-1251", 1, 1, false);
        var text = AvailableText.capture(preview, ready, null);
        assertEquals(List.of("new head", "new middle"), strings(text));
        assertEquals(0, text.tailCount());
        assertEquals("windows-1251", text.encoding);
    }

    @Test void codecChangesInvalidateSharedSourceIdentityWithoutChangingNumericEpochs() {
        var source = ImmutableLineSources.fromStringBacked(List.of("ASCII shared by both decoders"));
        var utf8 = AvailableText.capture(null, new DocumentReadyRange(source, 100, 100, "UTF-8", 1, 1, true), null);
        var legacy = AvailableText.capture(null, new DocumentReadyRange(source, 100, 100, "windows-1251", 1, 1, true), null);
        var sameCodec = AvailableText.capture(null, new DocumentReadyRange(source, 100, 100, "utf-8", 1, 1, true), null);
        assertFalse(utf8.sameContent(legacy));
        assertFalse(utf8.sameDecoding(legacy));
        assertTrue(utf8.sameContent(sameCodec));
        var live = new LogFrame(1, 1, 0, 100, 100, List.of("tail"), false, false, false,
            LogFrame.Change.INITIAL, List.of(0L), "windows-1251");
        assertEquals("windows-1251", AvailableText.capture(null, null, live).encoding);
    }

    @Test void unavailableMiddleIsMetadataAndTailNumbersRemainRelative() {
        var preview = preview(List.of("head0", "head1"), List.of("tail0", "tail1"), 20, 100,
            List.of(80L, 90L));
        var text = AvailableText.capture(preview, null, null);
        assertEquals(2, text.headCount());
        assertEquals(2, text.tailCount());
        assertEquals(5, text.count());
        assertTrue(text.isGap(2));
        assertEquals(1, text.number(0));
        assertEquals(2, text.number(1));
        assertEquals(-2, text.number(3));
        assertEquals(-1, text.number(4));
        assertEquals(0, text.sourceLine(3));
        assertEquals(1, text.sourceLine(4));
        assertEquals(2, text.parts().size());
        assertEquals(40, text.coveredBytes);
        assertFalse(text.complete);
    }

    @Test void repeatedCaptureOfTheSamePreviewHasStableContentIdentity() {
        var preview = preview(List.of("head"), List.of("tail"), 10, 100, List.of(90L));
        var first = AvailableText.capture(preview, null, null);
        var second = AvailableText.capture(preview, null, null);
        assertTrue(first.sameContent(second), "Cursor-only frames must not restart an expanding query");
    }

    @Test void overlappingPreparedPrefixAndTailKeepEachPhysicalLineOnce() {
        var preview = preview(List.of("0"), List.of("2", "3", "4"), 10, 50,
            List.of(20L, 30L, 40L));
        var ready = ready(List.of("0", "1", "2"), 30, 50, false, 1);
        var text = AvailableText.capture(preview, ready, null);
        assertFalse(text.gap);
        assertEquals(1, text.tailSkip);
        assertEquals(5, text.count());
        assertEquals(1, text.sourceLine(3));
        assertEquals(2, text.sourceLine(4));
        assertEquals(50, text.coveredBytes);
        assertEquals(List.of("0", "1", "2", "3", "4"), strings(text));
    }

    @Test void finalPreparedDocumentUsesOneCompletePositiveNumberedRange() {
        var preview = preview(List.of("0"), List.of("3", "4"), 10, 50, List.of(30L, 40L));
        var ready = ready(List.of("0", "1", "2", "3", "4"), 50, 50, true, 1);
        var text = AvailableText.capture(preview, ready, null);
        assertTrue(text.complete);
        assertFalse(text.gap);
        assertEquals(0, text.tailCount());
        assertEquals(5, text.count());
        assertEquals(5, text.number(4));
        assertEquals(1, text.parts().size());
    }

    @Test void aRotatedLiveTailDoesNotJoinThePreviousGenerationsPreparedPrefix() {
        var ready = ready(List.of("old history"), 100, 100, true, 1);
        var live = new LogFrame(2, 1, 180, 200, 200, List.of("new tail0", "new tail1"),
            false, false, false, LogFrame.Change.ROTATED, List.of(180L, 190L));
        var text = AvailableText.capture(null, ready, live);
        assertEquals(2, text.generation);
        assertEquals(0, text.headCount());
        assertEquals(2, text.tailCount());
        assertEquals(List.of("new tail0", "new tail1"), strings(text));
        assertFalse(text.complete);
    }

    @Test void previewFromANewGenerationDoesNotJoinThePreviousLiveTail() {
        var preview = preview(List.of("new head"), List.of("new tail"), 10, 100,
            List.of(90L)).withSourceGeneration(2);
        var live = new LogFrame(1, 1, 180, 200, 200, List.of("old tail"),
            false, false, false, LogFrame.Change.APPEND, List.of(180L));
        var text = AvailableText.capture(preview, null, live);
        assertEquals(0, text.headCount());
        assertEquals(List.of("old tail"), strings(text));
        assertEquals(1, text.generation);
    }

    @Test void appendReplacesTheOldEmptyEofRowInsteadOfDuplicatingIt() {
        var ready = new DocumentReadyRange(ImmutableLineSources.fromStringBacked(List.of("a", "")),
            2, 2, "UTF-8", 1, 1, true, 2);
        var live = new LogFrame(1, 2, 0, 4, 4, List.of("a", "a", ""), false, false,
            false, LogFrame.Change.APPEND, List.of(0L, 2L, 4L));
        var text = AvailableText.capture(null, ready, live);
        assertEquals(List.of("a", "a", ""), strings(text));
        assertEquals(1, text.headCount());
        assertEquals(1, text.tailSkip);
        assertFalse(text.gap);
        assertEquals(4, text.coveredBytes);
    }

    @Test void appendJoinsTheUnterminatedLastLineAtItsPhysicalStart() {
        var ready = new DocumentReadyRange(ImmutableLineSources.fromStringBacked(List.of("a", "old")),
            5, 5, "UTF-8", 1, 1, true, 2);
        var live = new LogFrame(1, 2, 0, 8, 8, List.of("a", "older", ""), false, false,
            false, LogFrame.Change.APPEND, List.of(0L, 2L, 8L));
        var text = AvailableText.capture(null, ready, live);
        assertEquals(List.of("a", "older", ""), strings(text));
        assertEquals(2, text.readyBytes);
        assertEquals(8, text.coveredBytes);
        assertFalse(text.gap);
    }

    private static List<String> strings(AvailableText text) {
        var lines = new java.util.ArrayList<String>();
        for (var part : text.parts()) for (int line = part.first(); line < part.first() + part.count(); line++)
            lines.add(part.source().lineText(line).toString());
        return List.copyOf(lines);
    }

    static DocumentOpenPreview preview(List<String> head, List<String> tail, long headEnd,
                                       long observed, List<Long> offsets) {
        return new DocumentOpenPreview(head, tail, true, true, "UTF-8", false, observed,
            false, false, headEnd, offsets);
    }

    static DocumentReadyRange ready(List<String> lines, long bytes, long observed, boolean complete, long generation) {
        return new DocumentReadyRange(ImmutableLineSources.fromStringBacked(lines), bytes, observed,
            "UTF-8", generation, 1, complete);
    }
}
