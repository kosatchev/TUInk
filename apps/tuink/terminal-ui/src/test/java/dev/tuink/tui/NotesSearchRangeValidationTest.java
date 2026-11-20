package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.document.TextPosition;
import dev.tuink.editor.document.TextRange;
import dev.tuink.editor.search.SearchOptions;
import dev.tuink.notes.NoteDocument;
import dev.tuink.notes.NotesSearch;
import java.io.IOException;
import org.junit.jupiter.api.Test;

class NotesSearchRangeValidationTest {
    @Test void anchoredBodyRegexIsRevalidatedOnItsOriginalLogicalLine() throws Exception {
        String raw = "---\ntitle: Header\n---\nfirst\nneedle\nlast";
        var parsed = NoteDocument.parse(raw, "note.md"); int start = raw.indexOf("needle");
        var hit = new NotesSearch.Hit("note.md", new Object(), NotesSearch.Kind.BODY, start, start + 6, "needle", start, parsed.bodyStart(), start);
        assertEquals(new TextRange(new TextPosition(4, 0), new TextPosition(4, 6)),
            NotesWorkbench.matchRange(parsed, hit, "^needle$", new SearchOptions(false, SearchOptions.MatchMode.REGEX, true)));
        assertThrows(IOException.class, () -> NotesWorkbench.matchRange(parsed, hit, "^first$", new SearchOptions(false, SearchOptions.MatchMode.REGEX)));
    }

    @Test void titleRegexUsesDecodedTitleCoordinatesAndNavigatesOnlyToBodyStart() throws Exception {
        var parsed = NoteDocument.parse("---\ntitle: 'Needle'\n---\nbody", "note.md");
        var hit = new NotesSearch.Hit("note.md", new Object(), NotesSearch.Kind.TITLE, 0, 6, "Needle", 0, parsed.bodyStart(), 0);
        var range = NotesWorkbench.matchRange(parsed, hit, "^needle$", new SearchOptions(true, SearchOptions.MatchMode.REGEX));
        assertTrue(range.isEmpty()); assertEquals(new TextPosition(3, 0), range.start());
    }

    @Test void wholeWordAndTheCapturedLogicalLineAreNotIgnoredByRevalidation() {
        var parsed = NoteDocument.parse("prefixneedle\nneedle", "note.md");
        var suffix = new NotesSearch.Hit("note.md", new Object(), NotesSearch.Kind.BODY, 6, 12, "prefixneedle", 0, 0, 0);
        assertThrows(IOException.class, () -> NotesWorkbench.matchRange(parsed, suffix, "needle", new SearchOptions(false, SearchOptions.MatchMode.SUBSTRING, true)));
        var wrongLine = new NotesSearch.Hit("note.md", new Object(), NotesSearch.Kind.BODY, 13, 19, "needle", 13, 0, 0);
        assertThrows(IOException.class, () -> NotesWorkbench.matchRange(parsed, wrongLine, "needle", SearchOptions.DEFAULT));
    }

    @Test void regexRevalidationUsesTheExplicitCpuAndCancellationContext() {
        var parsed = NoteDocument.parse("needle", "note.md");
        var hit = new NotesSearch.Hit("note.md", new Object(), NotesSearch.Kind.BODY, 0, 6, "needle", 0, 0, 0);
        var options = new SearchOptions(false, SearchOptions.MatchMode.REGEX);
        assertThrows(dev.tuink.core.SearchLimitException.class, () -> NotesWorkbench.matchRange(parsed, hit, "n.*e", options,
            dev.tuink.core.SearchOperationContext.bounded(0)));
        assertThrows(java.util.concurrent.CancellationException.class, () -> NotesWorkbench.matchRange(parsed, hit, "n.*e", options,
            dev.tuink.core.SearchOperationContext.cancellable(1000, () -> true)));
    }
}
