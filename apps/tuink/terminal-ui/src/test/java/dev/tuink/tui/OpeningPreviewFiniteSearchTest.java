package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuiframe.geometry.Rect;
import dev.tuink.core.SearchMatcher;
import dev.tuink.editor.search.SearchOptions;
import dev.tuink.editor.storage.DocumentReadyRange;
import java.util.List;
import org.junit.jupiter.api.Test;

class OpeningPreviewFiniteSearchTest {
    @Test void finiteRegexAndGlobHighlightEveryVisibleMatchWithoutReadingTheMegabyteSuffix() throws Exception {
        String line = "𐐀a λa aa ba ".repeat(100_000);
        for (var pattern : List.of(new Query("?a", SearchOptions.MatchMode.WILDCARD),
            new Query(".a", SearchOptions.MatchMode.REGEX),
            new Query("[a-z]{1,2}", SearchOptions.MatchMode.REGEX))) {
            var source = new PreviewReadCacheTest.Prefixes(List.of(line), false);
            var options = new SearchOptions(true, pattern.mode());
            var matcher = SearchMatcher.compile(pattern.text(), options);
            try (var view = new OpeningPreviewView()) {
                view.adoptReady(new DocumentReadyRange(source, 3_000_000, 3_000_000, "UTF-8", 1, 1, true));
                view.searchHighlight(pattern.text(), options, -1, 0, 0);
                long deadline = System.nanoTime() + 5_000_000_000L;
                OpeningPreviewView.DisplayRow row;
                do {
                    view.collect();
                    row = view.prepare(new Rect(0, 0, 80, 1), new Rect(0, 1, 80, 1), false).rows().getFirst();
                    assertTrue(System.nanoTime() < deadline, "bounded search viewport was not prepared");
                    if (row.text() == null) Thread.sleep(1);
                } while (row.text() == null);
                assertTrue(row.clipped());
                assertFalse(view.highlightLimited());
                int from = row.visible().glyphs().getFirst().from();
                int to = row.visible().glyphs().getLast().to();
                assertEquals(matcher.findIntersecting(line, from, to), row.matches(), pattern.toString());
                assertFalse(row.matches().isEmpty());
                assertEquals(0, source.fullReads.get());
                assertTrue(source.requested.stream().allMatch(units -> units < 16_384));
            }
        }
    }

    private record Query(String text, SearchOptions.MatchMode mode) {}
}
