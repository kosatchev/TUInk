package dev.tuink.language;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.editor.document.*;
import dev.tuink.editor.language.LanguageNavigation;
import dev.tuink.editor.storage.StorageOperation;
import java.util.List;
import org.junit.jupiter.api.Test;

class MarkdownNavigationRegressionTest {
    private static LanguageNavigation scan(String... lines) throws Exception {
        return LanguageModules.forFileName("note.md").navigation(
            new DocumentSnapshot(new DocumentId("markdown-regressions"), 1, List.of(lines)), StorageOperation.untracked());
    }

    @Test void containerHeadingsShareGlobalAnchorsAndKeepSourceColumns() throws Exception {
        var result = scan("> # Repeated", "", "- # Repeated", "", "1. > ## Repeated", "", "# Repeated");
        assertEquals(List.of("repeated", "repeated-1", "repeated-2", "repeated-3"),
            result.symbols().stream().map(LanguageNavigation.Symbol::anchor).toList());
        assertEquals(List.of(new TextPosition(0, 4), new TextPosition(2, 4), new TextPosition(4, 8), new TextPosition(6, 2)),
            result.symbols().stream().map(LanguageNavigation.Symbol::position).toList());
    }

    @Test void fencesAndIndentedCodeAreRelativeToTheirContainers() throws Exception {
        var result = scan("- ```", "  # Hidden", "  [hidden](hidden.md)", "  ```", "  # List heading", "",
            "> ~~~", "> # Hidden", "> ~~~", "> # Quote heading", "",
            "- item", "      # Indented code", "", "# End");
        assertEquals(List.of("List heading", "Quote heading", "End"),
            result.symbols().stream().map(LanguageNavigation.Symbol::name).toList());
        assertTrue(result.references().isEmpty());
    }

    @Test void multilineSetextHeadingsUseTheCompleteParagraphAndItsFirstPosition() throws Exception {
        var result = scan("First line", "second line", "===", "", "> Quoted first", "> quoted second", "> ---",
            "", "- Listed first", "  listed second", "  ===");
        assertEquals(List.of("First line second line", "Quoted first quoted second", "Listed first listed second"),
            result.symbols().stream().map(LanguageNavigation.Symbol::name).toList());
        assertEquals(List.of("first-line-second-line", "quoted-first-quoted-second", "listed-first-listed-second"),
            result.symbols().stream().map(LanguageNavigation.Symbol::anchor).toList());
        assertEquals(List.of(new TextPosition(0, 0), new TextPosition(4, 2), new TextPosition(8, 2)),
            result.symbols().stream().map(LanguageNavigation.Symbol::position).toList());
        assertTrue(scan("- First item", "- Second item", "---").symbols().isEmpty());
    }

    @Test void anOpeningThematicBreakNeedsAClosingDelimiterToBecomeFrontmatter() throws Exception {
        assertEquals(List.of("real-heading"), scan("---", "", "# Real heading").symbols().stream()
            .map(LanguageNavigation.Symbol::anchor).toList());
        assertEquals(List.of("real-heading"), scan("---", "# Metadata", "...", "# Real heading").symbols().stream()
            .map(LanguageNavigation.Symbol::anchor).toList());
    }

    @Test void balancedDestinationsAndReferenceLinksResolveDefinitionsFollowingTheirUse() throws Exception {
        var result = scan("[go](note(with-parens).md#part)", "[Guide][intro] and [Guide][] and [intro]", "",
            "[INTRO]: <guide with spaces.md#start> \"A title\"", "[Guide]: other.md", "",
            "`[hidden][intro]` <!-- [hidden](hidden.md) -->", "[web](https://example.test)");
        assertEquals(List.of("note(with-parens).md", "guide with spaces.md", "other.md", "guide with spaces.md"),
            result.references().stream().map(LanguageNavigation.Reference::path).toList());
        assertEquals(List.of("part", "start", "", "start"),
            result.references().stream().map(LanguageNavigation.Reference::anchor).toList());
        assertEquals(new TextRange(new TextPosition(0, 0), new TextPosition(0, 31)), result.references().get(0).range());
        assertEquals(new TextPosition(1, 0), result.references().get(1).range().start());
    }

    @Test void linkDestinationsDecodeEscapesAndEntitiesAndKeepTitlesOutOfThePath() throws Exception {
        var result = scan("[a](note\\(one\\).md#part \"title) with [brackets]\")",
            "> [b](<note(two).md#part> 'a title)')", "[c](a&amp;b.md)", "[missing][unknown]");
        assertEquals(List.of("note(one).md", "note(two).md", "a&b.md"),
            result.references().stream().map(LanguageNavigation.Reference::path).toList());
        assertEquals(new TextPosition(1, 2), result.references().get(1).range().start());
    }

    @Test void referenceDefinitionsUseTheFirstValueAndIgnoreDefinitionsInsideCode() throws Exception {
        var result = scan("[one][label]", "", "[label]: first.md", "[LABEL]: second.md", "",
            "```", "[hidden]: hidden.md", "```", "[two][hidden]", "[unclosed](no.md \"title)");
        assertEquals(List.of("first.md"), result.references().stream().map(LanguageNavigation.Reference::path).toList());
    }

    @Test void paragraphContinuationsDoNotInventContainerOrCodeBoundaries() throws Exception {
        var indented = scan("First", "    second", "===");
        assertEquals(List.of("first-second"), indented.symbols().stream().map(LanguageNavigation.Symbol::anchor).toList());
        assertTrue(scan("- First", "second", "===").symbols().isEmpty());
        assertTrue(scan("> First", "second", "===").symbols().isEmpty());
        var endedQuote = scan("> ```", "> code", "", "> # Visible");
        assertEquals(List.of("visible"), endedQuote.symbols().stream().map(LanguageNavigation.Symbol::anchor).toList());
    }
}
