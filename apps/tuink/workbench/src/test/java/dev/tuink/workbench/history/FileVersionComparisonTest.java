package dev.tuink.workbench.history;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.editor.document.*;
import dev.tuink.editor.storage.*;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class FileVersionComparisonTest {
    @Test void providerBackedFormatMetadataIsPreparedOnlyDuringComparison() {
        var resident = new java.util.concurrent.atomic.AtomicBoolean();
        var separators = new ImmutableLineSeparatorSource() {
            public int size() { return 1; }
            public String get(int index) {
                if (!resident.get()) throw new TextReadPendingException(operation -> { operation.checkCancelled(); resident.set(true); });
                return "\r\n";
            }
        };
        var text = ImmutableLineSources.fromStrings(List.of("stable", ""));
        var metadata = DocumentFileMetadata.newDocument(2).withLineSeparators(LineSeparatorSequence.fromSource(separators));
        var before = new FileVersionComparison.Version(text, metadata, "provider");
        assertFalse(resident.get());
        var result = HistoryTestProviders.comparison().compare(before, version(text), () -> false);
        assertTrue(resident.get()); assertEquals("File format changed", result.notice());
    }
    @Test void oversizedLogicalLinesAreRejectedBeforeTheyReachTheRenderer() {
        var large = version(ImmutableLineSources.fromStrings(List.of("x".repeat(65_537))));
        assertThrows(IllegalArgumentException.class, () -> HistoryTestProviders.comparison().compare(large, large, () -> false));
    }
    @Test void sharedRangesAreSkippedAndOnlyChangedGapsAndContextAreRead() {
        var reads = new AtomicInteger();
        ImmutableLineSource base = new ImmutableLineSource() {
            public int lineCount() { return 10_000; }
            public ImmutableText lineText(int index) { reads.incrementAndGet(); return ImmutableText.of("line " + index); }
        };
        ImmutableLineSource changed = new ImmutableLineSource() {
            public int lineCount() { return base.lineCount(); }
            public ImmutableText lineText(int index) { return index == 5000 ? ImmutableText.of("edited\tЖ 🧑‍💻") : base.lineText(index); }
            public List<Span> spans() { return List.of(new Span(base, 0, 5000), new Span(
                ImmutableLineSources.fromStrings(List.of("edited\tЖ 🧑‍💻")), 0, 1), new Span(base, 5001, 4999)); }
        };
        var result = HistoryTestProviders.comparison().compare(version(base), version(changed), () -> false);
        assertTrue(result.rows().stream().anyMatch(row -> row.marker() == '+' && row.text().equals("edited\tЖ 🧑‍💻")));
        assertTrue(result.rows().stream().anyMatch(row -> row.marker() == '-' && row.text().equals("line 5000")));
        assertTrue(reads.get() < 40, "Unchanged text should remain lazy: " + reads);
    }
    @Test void finalNewlinesAndMixedFileFormatsAreVisibleWithoutAddingControlCharactersToText() {
        var before = version(ImmutableLineSources.fromStrings(List.of("same")));
        var after = version(ImmutableLineSources.fromStrings(List.of("same", "")));
        var changed = HistoryTestProviders.comparison().compare(before, after, () -> false);
        assertTrue(changed.rows().stream().anyMatch(row -> row.text().contains("No newline")));
        assertTrue(changed.rows().stream().anyMatch(row -> row.marker() == '+' && row.text().equals("same")));
        var lines = ImmutableLineSources.fromStrings(List.of("one", "two", ""));
        var mixed = DocumentFileMetadata.newDocument(3).withLineSeparator(0, "\r");
        var result = HistoryTestProviders.comparison().compare(version(lines), new FileVersionComparison.Version(lines, mixed, "mixed"), () -> false);
        assertEquals("File format changed", result.notice());
        assertTrue(result.rows().stream().noneMatch(row -> row.text().contains("\r")));
    }
    @Test void unknownSizeInputsAreBoundedAndCancellationIsHonored() {
        ImmutableLineSource unknown = new ImmutableLineSource() {
            public int lineCount() { return 200; }
            public ImmutableText lineText(int index) { return ImmutableText.of("x".repeat(10_000)); }
        };
        assertThrows(IllegalArgumentException.class, () -> HistoryTestProviders.comparison().compare(
            version(ImmutableLineSources.fromStrings(List.of(""))), version(unknown), () -> false));
        assertThrows(java.io.UncheckedIOException.class, () -> HistoryTestProviders.comparison().compare(version(unknown), version(unknown), () -> true));
    }
    private static FileVersionComparison.Version version(ImmutableLineSource source) {
        return new FileVersionComparison.Version(source, DocumentFileMetadata.newDocument(source.lineCount()), "version");
    }
}
