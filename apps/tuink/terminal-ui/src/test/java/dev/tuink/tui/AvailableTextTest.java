package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.storage.DocumentOpenPreview;
import dev.tuink.editor.storage.DocumentReadyRange;
import dev.tuink.editor.storage.log.LogFrame;
import java.util.List;
import org.junit.jupiter.api.Test;

class AvailableTextTest {
    @org.junit.jupiter.api.io.TempDir java.nio.file.Path directory;

    @Test void adjacentFragmentsOfOnePhysicalLineKeepMatchesAcrossEverySearchModeAndEncoding() throws Exception {
        int maximum = DocumentOpenPreview.MAX_CODE_UNITS_PER_FRAGMENT;
        for (var mode : List.of(dev.tuink.editor.storage.DocumentOpenMode.UTF_8,
                dev.tuink.editor.storage.DocumentOpenMode.UTF_16LE, dev.tuink.editor.storage.DocumentOpenMode.UTF_16BE,
                dev.tuink.editor.storage.DocumentOpenMode.WINDOWS_1251)) {
            boolean utf16 = mode == dev.tuink.editor.storage.DocumentOpenMode.UTF_16LE
                || mode == dev.tuink.editor.storage.DocumentOpenMode.UTF_16BE;
            var charset = java.nio.charset.Charset.forName(switch (mode) {
                case UTF_16LE -> "UTF-16LE"; case UTF_16BE -> "UTF-16BE";
                case WINDOWS_1251 -> "windows-1251"; default -> "UTF-8";
            });
            int first = utf16 ? maximum - 1 : maximum;
            String body = "a".repeat(first - 1) + "AB" + "b".repeat(maximum - 1);
            var file = directory.resolve("adjacent-" + mode + ".txt");
            java.nio.file.Files.writeString(file, (utf16 ? "\uFEFF" : "") + body, charset);
            var context = new dev.tuink.editor.storage.DocumentOpenContext(
                dev.tuink.editor.storage.ResourceMode.AUTO, dev.tuink.editor.storage.StorageOperation.untracked(), true);
            var resource = dev.tuink.storage.jvm.JvmDocumentStorage.resource(file);
            try (var reader = ((dev.tuink.editor.storage.log.LogDocumentStorage) resource.storage()).openLog(resource,
                    dev.tuink.editor.storage.log.LogReadOptions.DEFAULT.withOpenMode(mode), context.operation())) {
                reader.preview(context);
            }
            var preview = context.preview();
            assertEquals(preview.headEndByteOffset(), preview.tailLineByteOffsets().getFirst(), mode.toString());
            assertEquals(DocumentOpenPreview.HeadBoundary.WITHIN_LINE, preview.headBoundary());
            var text = AvailableText.capture(preview, null, null);
            assertEquals(1, text.count()); assertEquals(0, text.tailCount()); assertFalse(text.gap);
            assertEquals(java.nio.file.Files.size(file), text.coveredBytes);
            for (var matchMode : dev.tuink.editor.search.SearchOptions.MatchMode.values())
                assertEquals(1, matches(text, "AB", new dev.tuink.editor.search.SearchOptions(false, matchMode)), mode + " · " + matchMode);
            var regex = new dev.tuink.editor.search.SearchOptions(false, dev.tuink.editor.search.SearchOptions.MatchMode.REGEX);
            assertEquals(0, matches(text, "A$|^B", regex), "A fragment endpoint cannot act as a physical line boundary");
            assertEquals(0, matches(text, "AB", new dev.tuink.editor.search.SearchOptions(false,
                dev.tuink.editor.search.SearchOptions.MatchMode.SUBSTRING, true)), "Both sides retain their word context");
            assertTrue(text.sameContent(AvailableText.capture(preview, null, null)));
        }
    }

    @Test void completedRowsAtTheTextBudgetKeepTheirSeparatorsAndDoNotJoinTheNextRow() throws Exception {
        int maximum = DocumentOpenPreview.MAX_CODE_UNITS_PER_FRAGMENT;
        for (String newline : List.of("\n", "\r\n", "\r")) {
            var file = directory.resolve("adjacent-rows-" + newline.length() + ".txt");
            java.nio.file.Files.writeString(file, "a".repeat(maximum) + newline + "b".repeat(maximum));
            var context = new dev.tuink.editor.storage.DocumentOpenContext(
                dev.tuink.editor.storage.ResourceMode.AUTO, dev.tuink.editor.storage.StorageOperation.untracked(), true);
            var resource = dev.tuink.storage.jvm.JvmDocumentStorage.resource(file);
            resource.storage().load(resource, dev.tuink.editor.storage.DocumentOpenMode.UTF_8, false, context);
            var preview = context.preview();
            assertEquals(maximum + newline.length(), preview.headEndByteOffset());
            assertEquals(DocumentOpenPreview.HeadBoundary.NEXT_LINE, preview.headBoundary());
            assertEquals(preview.headEndByteOffset(), preview.tailLineByteOffsets().getFirst());
            var text = AvailableText.capture(preview, null, null);
            assertEquals(2, text.count()); assertEquals(1, text.tailCount()); assertFalse(text.gap);
            assertEquals(java.nio.file.Files.size(file), text.coveredBytes);
            assertEquals(0, matches(text, "ab", dev.tuink.editor.search.SearchOptions.DEFAULT));
            assertEquals(1, matches(text, "^b", new dev.tuink.editor.search.SearchOptions(false,
                dev.tuink.editor.search.SearchOptions.MatchMode.REGEX)));
        }
    }

    @Test void anEmptyFileHasOneLogicalRowAndUnknownOrMissingTextCannotAuthorizeJoining() {
        var empty = new DocumentOpenPreview(List.of(""), List.of(""), false, false, "UTF-8", false,
            0, false, false, 0, List.of(0L), 1, DocumentOpenPreview.HeadBoundary.WITHIN_LINE);
        var text = AvailableText.capture(empty, null, null);
        assertEquals(List.of(""), strings(text)); assertFalse(text.gap);
        var unknown = preview(List.of("A"), List.of("B"), 1, 2, List.of(1L));
        assertEquals(2, AvailableText.capture(unknown, null, null).count(), "Unknown physical context must stay separate");
        var gap = new DocumentOpenPreview(List.of("A"), List.of("B"), true, true, "UTF-8", false,
            3, false, false, 1, List.of(2L), 1, DocumentOpenPreview.HeadBoundary.WITHIN_LINE);
        assertTrue(AvailableText.capture(gap, null, null).gap, "A real missing byte cannot be joined away");
        var ready = ready(List.of("A"), 1, 2, false, 1);
        var nextLine = new dev.tuink.editor.storage.log.LogFrame(1, 1, 1, 2, 2, List.of("B"),
            false, false, false, dev.tuink.editor.storage.log.LogFrame.Change.INITIAL, List.of(1L), "UTF-8");
        assertEquals(List.of("A", "B"), strings(AvailableText.capture(null, ready, nextLine)),
            "An indexed prefix publishes complete rows; its adjacent live row stays independent");
    }

    private static long matches(AvailableText text, String query, dev.tuink.editor.search.SearchOptions options) throws Exception {
        var matcher = dev.tuink.core.SearchMatcher.compile(query, options);
        long count = 0;
        for (var part : text.parts()) try (var lines = part.source().openLineCursor(part.first(), part.count(),
                dev.tuink.editor.storage.StorageOperation.untracked())) {
            while (lines.next()) count += matcher.countMatchesLong(lines.line());
        }
        return count;
    }

    @Test void aPreviewBudgetEndingAtALineSeparatorDoesNotInventAnEmptyTailLine() throws Exception {
        for (String newline : List.of("\n", "\r\n", "\r")) {
            var file = directory.resolve("budget-boundary.txt");
            java.nio.file.Files.writeString(file,
                "a".repeat(DocumentOpenPreview.MAX_CODE_UNITS_PER_FRAGMENT) + newline + "NEEDLE");
            var resource = dev.tuink.storage.jvm.JvmDocumentStorage.resource(file);
            var operation = dev.tuink.editor.storage.StorageOperation.untracked();
            var context = new dev.tuink.editor.storage.DocumentOpenContext(
                dev.tuink.editor.storage.ResourceMode.AUTO, operation, true);
            resource.storage().load(resource, dev.tuink.editor.storage.DocumentOpenMode.UTF_8, false, context);
            var text = AvailableText.capture(context.preview(), null, null);
            assertEquals(1, text.headCount());
            assertEquals(1, text.tailCount());
            assertFalse(text.gap);
            assertEquals("NEEDLE", text.tail.readLine(text.tailSkip, operation).toString());
            assertEquals(java.nio.file.Files.size(file), text.coveredBytes);
            assertTrue(text.sameContent(AvailableText.capture(context.preview(), null, null)));
            var matcher = dev.tuink.core.SearchMatcher.compile("^$",
                new dev.tuink.editor.search.SearchOptions(false, dev.tuink.editor.search.SearchOptions.MatchMode.REGEX));
            long emptyMatches = 0;
            for (var part : text.parts()) for (int row = part.first(); row < part.first() + part.count(); row++)
                emptyMatches += matcher.countMatchesLong(part.source().readLine(row, operation));
            assertEquals(0, emptyMatches);
        }
    }

    @Test void completeOverlappingTailLinesAreSkippedEvenInsideTheirEncodedSeparators() {
        for (var charset : List.of(java.nio.charset.StandardCharsets.UTF_8, java.nio.charset.StandardCharsets.UTF_16LE,
                java.nio.charset.StandardCharsets.UTF_16BE, java.nio.charset.Charset.forName("windows-1251"))) {
            for (String newline : List.of("\n", "\r\n", "\r")) {
                String head = "Б head";
                long nextLine = (head + newline).getBytes(charset).length;
                long end = (head + newline + "NEEDLE").getBytes(charset).length;
                for (int separatorUnits = 0; separatorUnits <= newline.length(); separatorUnits++) {
                    long boundary = (head + newline.substring(0, separatorUnits)).getBytes(charset).length;
                    var preview = new DocumentOpenPreview(List.of(head), List.of(head, "NEEDLE"), true, true,
                        charset.name(), false, end, false, false, boundary, List.of(0L, nextLine));
                    var live = new LogFrame(1, 1, 0, end, end, preview.tailLines(), false, false, false,
                        LogFrame.Change.INITIAL, preview.tailLineByteOffsets(), charset.name());
                    for (boolean follow : List.of(false, true)) {
                        var text = AvailableText.capture(preview, null, follow ? live : null);
                        assertEquals(List.of(head, "NEEDLE"), strings(text));
                        assertEquals(1, text.tailCount());
                        assertFalse(text.gap);
                        assertEquals(end, text.coveredBytes);
                    }
                }
            }
        }
    }

    @Test void overlappingPartsOfALongPhysicalLineKeepTheEndWithoutDuplicateSearchHits() throws Exception {
        var file = directory.resolve("long-line.txt");
        java.nio.file.Files.writeString(file, "a".repeat(200_000) + "OVERLAP" + "b".repeat(900_000) + "NEEDLE");
        var resource = dev.tuink.storage.jvm.JvmDocumentStorage.resource(file);
        var operation = dev.tuink.editor.storage.StorageOperation.untracked();
        var context = new dev.tuink.editor.storage.DocumentOpenContext(dev.tuink.editor.storage.ResourceMode.AUTO, operation, true);
        resource.storage().load(resource, dev.tuink.editor.storage.DocumentOpenMode.UTF_8, false, context);
        var preview = context.preview();
        assertTrue(preview.tailLines().getLast().endsWith("NEEDLE"));
        var text = AvailableText.capture(preview, null, null);
        assertEquals(1, text.headCount()); assertEquals(0, text.tailCount());
        assertFalse(text.gap, "Overlapping fragments cover one continuous physical line");
        assertTrue(text.prefix.readLine(0, operation).toString().endsWith("NEEDLE"));
        assertEquals(java.nio.file.Files.size(file), text.coveredBytes);
        assertTrue(text.sameContent(AvailableText.capture(preview, null, null)));
        for (String query : List.of("OVERLAP", "NEEDLE")) {
            var matcher = dev.tuink.core.SearchMatcher.compile(query, dev.tuink.editor.search.SearchOptions.DEFAULT);
            long count = 0;
            for (var part : text.parts()) for (int row = part.first(); row < part.first() + part.count(); row++)
                count += matcher.countMatchesLong(part.source().readLine(row, operation));
            assertEquals(1, count, query);
        }
    }

    @Test void splitLineByteBoundariesRespectUtf8Utf16AndLegacyEncodingsForPreviewAndLiveFrames() throws Exception {
        for (var charset : List.of(java.nio.charset.StandardCharsets.UTF_8, java.nio.charset.StandardCharsets.UTF_16LE,
                java.nio.charset.StandardCharsets.UTF_16BE, java.nio.charset.Charset.forName("windows-1251"))) {
            String shared = charset.name().equals("windows-1251") ? "Б" : "🙂Б";
            String head = "a" + shared, tail = shared + "NEEDLE";
            long headEnd = head.getBytes(charset).length, end = (head + "NEEDLE").getBytes(charset).length;
            var preview = new DocumentOpenPreview(List.of(head), List.of(tail), true, true, charset.name(), false,
                end, false, false, headEnd, List.of(1L * "a".getBytes(charset).length));
            var live = new LogFrame(1, 1, "a".getBytes(charset).length, end, end, List.of(tail), true, true, false,
                LogFrame.Change.INITIAL, preview.tailLineByteOffsets(), charset.name());
            for (boolean follow : List.of(false, true)) {
                var text = AvailableText.capture(preview, null, follow ? live : null);
                assertEquals(List.of(head + "NEEDLE"), strings(text));
                assertEquals(0, text.tailCount());
                assertFalse(text.gap); assertEquals(end, text.coveredBytes);
                assertTrue(text.sameContent(AvailableText.capture(preview, null, follow ? live : null)));
            }
        }
    }

    @Test void searchKeepsMatchesAcrossTheRealOneMiPreviewBoundary() throws Exception {
        var file = directory.resolve("boundary.txt");
        java.nio.file.Files.writeString(file, "a".repeat(DocumentOpenPreview.MAX_CODE_UNITS_PER_FRAGMENT - 1)
            + "AB" + "x".repeat(100_000));
        var resource = dev.tuink.storage.jvm.JvmDocumentStorage.resource(file);
        var operation = dev.tuink.editor.storage.StorageOperation.untracked();
        var context = new dev.tuink.editor.storage.DocumentOpenContext(dev.tuink.editor.storage.ResourceMode.AUTO, operation, true);
        resource.storage().load(resource, dev.tuink.editor.storage.DocumentOpenMode.UTF_8, false, context);
        var text = AvailableText.capture(context.preview(), null, null);
        assertEquals(1, text.count());
        for (var mode : dev.tuink.editor.search.SearchOptions.MatchMode.values()) {
            var matcher = dev.tuink.core.SearchMatcher.compile("AB", new dev.tuink.editor.search.SearchOptions(false, mode));
            long matches = 0;
            for (var part : text.parts()) try (var lines = part.source().openLineCursor(part.first(), part.count(), operation)) {
                while (lines.next()) matches += matcher.countMatchesLong(lines.line());
            }
            assertEquals(1, matches, mode.toString());
        }
    }

    @Test void joinedPreviewKeepsWholeWordAndRegexContextAndNoticesTailOnlyChanges() throws Exception {
        var preview = preview(List.of("xneed"), List.of("needle y", "next"), 5, 14, List.of(1L, 10L));
        var text = AvailableText.capture(preview, null, null);
        assertEquals(List.of("xneedle y", "next"), strings(text));
        assertFalse(text.gap); assertEquals(14, text.coveredBytes);
        var line = text.prefix.readLine(0, dev.tuink.editor.storage.StorageOperation.untracked());
        var regex = new dev.tuink.editor.search.SearchOptions(false, dev.tuink.editor.search.SearchOptions.MatchMode.REGEX);
        for (String query : List.of("need$", "^needle"))
            assertEquals(0, dev.tuink.core.SearchMatcher.compile(query, regex).countMatchesLong(line));
        assertEquals(1, dev.tuink.core.SearchMatcher.compile("need.*y", regex).countMatchesLong(line));
        assertEquals(0, dev.tuink.core.SearchMatcher.compile("needle", new dev.tuink.editor.search.SearchOptions(false,
            dev.tuink.editor.search.SearchOptions.MatchMode.SUBSTRING, true)).countMatchesLong(line));
        assertTrue(text.sameContent(AvailableText.capture(preview, null, null)));
        var changed = new DocumentOpenPreview(preview.headLines(), List.of("needle z", "next"), true, true,
            "UTF-8", false, 14, false, false, 5, List.of(1L, 10L));
        assertFalse(text.sameContent(AvailableText.capture(changed, null, null)),
            "A joined head must include the captured tail identity, even at the same byte size");
    }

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

    @Test void aLineStartInsideATailLineCannotJoinTwoSnapshots() {
        var ready = new DocumentReadyRange(ImmutableLineSources.fromStringBacked(List.of("HEAD", "X", "a")),
            8, 8, "UTF-8", 1, 1, true, 7);
        for (String line : List.of("XЖ2", "Xab2")) {
            var live = new LogFrame(1, 2, 0, 9, 9, List.of("HEAD", line), false, true,
                false, LogFrame.Change.APPEND, List.of(0L, 5L), "UTF-8");
            var text = AvailableText.capture(null, ready, live);
            assertEquals(live.lines(), strings(text));
            assertEquals(0, text.headCount());
            assertFalse(text.complete);
        }
    }

    @Test void aPreviewWithIncompatibleTailKeepsItsHead() {
        var preview = preview(List.of("HEAD", "X"), List.of("XЖ2"), 7, 9, List.of(5L));
        var text = AvailableText.capture(preview, null, null);
        assertEquals(List.of("HEAD", "X"), strings(text));
        assertEquals(7, text.coveredBytes);
        assertFalse(text.complete);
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
