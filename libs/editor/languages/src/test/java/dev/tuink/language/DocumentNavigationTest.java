package dev.tuink.language;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.editor.document.*;
import dev.tuink.editor.language.*;
import dev.tuink.editor.storage.StorageOperation;
import java.util.List;
import org.junit.jupiter.api.Test;

class DocumentNavigationTest {
    private static DocumentView document(List<String> lines) {
        return new DocumentView() {
            public DocumentId documentId() { return new DocumentId("navigation-test"); }
            public long revision() { return 7; }
            public int lineCount() { return lines.size(); }
            public String line(int index) { return lines.get(index); }
        };
    }
    private static LanguageNavigation scan(String file, String... lines) throws Exception {
        var document = document(List.of(lines));
        return LanguageModules.detect(file, lines.length == 0 ? "" : lines[0]).navigation(document, StorageOperation.untracked());
    }

    @Test void pythonDeclarationsExcludeLiteralTextAndRetainTheSnapshotRevision() throws Exception {
        var result = scan("f.py", "class A:", "  async def run(self):", "    text = \"\"\"", "def fake():", "    \"\"\"", "def run():");
        assertEquals(List.of("A", "run", "run"), result.symbols().stream().map(LanguageNavigation.Symbol::name).toList());
        assertEquals(7, result.revision());
        assertEquals(new DocumentId("navigation-test"), result.document());
    }

    @Test void pythonNamesKeepUnicodeLettersCombiningMarksAndSupplementaryCodePoints() throws Exception {
        var names = List.of("функция", "café", "cafe\u0301", "变量", "\uD835\uDC9C_name");
        for (String name : names) {
            var result = scan("f.py", "def " + name + "():", "    pass", "class " + name + ":", "    pass",
                "async def " + name + "():", "    pass");
            assertEquals(List.of(name, name, name), result.symbols().stream().map(LanguageNavigation.Symbol::name).toList());
            assertEquals(List.of(new TextPosition(0, 4), new TextPosition(2, 6), new TextPosition(4, 10)),
                result.symbols().stream().map(LanguageNavigation.Symbol::position).toList());
            for (int caret = 0; caret <= name.length(); caret++)
                assertEquals(name, LanguageNames.at(LanguageId.PYTHON, name + "()", caret), name + " @" + caret);
        }
        assertTrue(scan("f.py", "def \u0301invalid():", "def 123():").symbols().isEmpty());
    }

    @Test void shellFunctionDiscoveryAndLookupShareWholeNamesAndCompoundBodies() throws Exception {
        for (String name : List.of("run", "foo-bar", "case::fold", "while.loop", "функция", "for\u2003tool")) {
            for (String opening : List.of(name + "() (", "function " + name + "() (", name + "() {", "function " + name + " {")) {
                var result = scan("f.sh", opening, "    :", opening.endsWith("(") ? ")" : "}");
                assertEquals(List.of(name), result.symbols().stream().map(LanguageNavigation.Symbol::name).toList(), opening);
                for (int caret = 0; caret <= name.length(); caret++)
                    assertEquals(name, LanguageNames.at(LanguageId.SHELL, name + " argument", caret));
            }
        }
        assertEquals(List.of("run"), scan("f.sh", "run() if true; then", "    :", "fi").symbols().stream()
            .map(LanguageNavigation.Symbol::name).toList());
        for (String line : List.of("function 'fake' {", "function \"fake\" {", "'fake'() {", "echo run() {", "run() argument"))
            assertTrue(scan("f.sh", line).symbols().isEmpty(), line);
    }

    @Test void definitionLookupKeepsItsBudgetAndDoesNotReturnAPartialLongName() {
        for (var language : List.of(LanguageId.PYTHON, LanguageId.SHELL)) {
            String name = "a".repeat(512);
            for (int caret : List.of(0, 1, 255, 511, 512)) assertEquals("", LanguageNames.at(language, name, caret));
            assertEquals(name.substring(1), LanguageNames.at(language, name.substring(1), 511));
        }
        assertEquals("other", LanguageNames.at(LanguageId.PYTHON, "name.other()", 7));
        assertEquals("foo-bar", LanguageNames.at(LanguageId.SHELL, "'foo-bar'", 4));
    }

    @Test void shellSymbolsAndStaticReferencesExcludeCommentsStringsAndHeredocs() throws Exception {
        var result = scan("run", "#!/bin/bash", "f() {", "  cat <<EOF", "fake() {", "EOF", "}",
            "function g {", "}", "source './literal.sh'", "# source ./comment.sh", "echo 'source ./string.sh'", "echo source ./argument.sh", "source \"$root/dynamic.sh\"");
        assertEquals(List.of("f", "g"), result.symbols().stream().map(LanguageNavigation.Symbol::name).toList());
        assertEquals(List.of("./literal.sh"), result.references().stream().map(LanguageNavigation.Reference::path).toList());
    }

    @Test void escapedShellOperatorsCannotTurnArgumentsIntoSourceCommands() throws Exception {
        for (char operator : ";|&()".toCharArray()) {
            for (String command : List.of("source", ".")) {
                String line = "echo \\" + operator + " " + command + " ./argument.sh";
                assertTrue(scan("f.sh", line).references().isEmpty(), line);
            }
        }
        var result = scan("f.sh", "echo \\\\; source './first.sh'", "echo ok | . ./second.sh",
            "echo ok && source ./third.sh", "source ./fourth.sh");
        assertEquals(List.of("./first.sh", "./second.sh", "./third.sh", "./fourth.sh"),
            result.references().stream().map(LanguageNavigation.Reference::path).toList());
    }

    @Test void markdownHeadingsAndLiteralLinksExcludeExamplesAndNumberDuplicateAnchors() throws Exception {
        var result = scan("f.md", "# Title", "Title", "=====", "```md", "# Fake", "[x](fake.md)", "```", "    # Fake", "[target](other.md#part \"with [brackets]\")", "[web](https://example.com)");
        assertEquals(List.of("title", "title-1"), result.symbols().stream().map(LanguageNavigation.Symbol::anchor).toList());
        assertEquals(1, result.references().size());
        assertEquals("other.md", result.references().get(0).path());
        assertEquals("part", result.references().get(0).anchor());
    }

    @Test void unknownIncompleteAndOversizedDocumentsReturnBoundedResultsAndHonorCancellation() throws Exception {
        assertTrue(scan("file.txt", "def fake():").symbols().isEmpty());
        assertTrue(scan("f.py", "def proven():", "\"\"\"", "def incomplete():").symbols().size() == 1);
        assertTrue(scan("f.py", "x".repeat(65_537)).limited());
        var cancelled = StorageOperation.untracked(); cancelled.requestCancellation();
        assertThrows(java.io.InterruptedIOException.class, () -> LanguageModules.forFileName("f.py")
            .navigation(document(List.of("def f():")), cancelled));
    }

    @Test void markdownFrontmatterDoesNotCreateHeadingTargets() throws Exception {
        var result = scan("f.md", "---", "# metadata comment", "---", "# Real");
        assertEquals(List.of("Real"), result.symbols().stream().map(LanguageNavigation.Symbol::name).toList());
    }

    @Test void generatedHeadingSuffixesCannotCollideWithLiteralHeadingNames() throws Exception {
        var result = scan("f.md", "# X", "# X", "# X-1", "# X", "# X-1", "# X-1-1");
        assertEquals(List.of("x", "x-1", "x-1-1", "x-2", "x-1-2", "x-1-1-1"),
            result.symbols().stream().map(LanguageNavigation.Symbol::anchor).toList());
    }

    @Test void markdownCommentsDoNotCreateTargetsOrConsumeVisibleHeadingAnchors() throws Exception {
        var result = scan("f.md", "<!--", "# Hidden", "[hidden](hidden.md)", "-->", "# Hidden",
            "<!-- [before](before.md) --> [visible](visible.md) <!-- [after](after.md) -->",
            "# Visible <!-- hidden heading suffix -->");
        assertEquals(List.of("hidden", "visible"), result.symbols().stream().map(LanguageNavigation.Symbol::anchor).toList());
        // A block HTML comment consumes its closing physical line, including text after '-->'.
        assertTrue(result.references().isEmpty());
    }

    @Test void markdownCodeSpansUseExactDelimiterRunsAndCanContinueWithinAParagraph() throws Exception {
        var result = scan("f.md", "`[one](one.md)` and ``[two `](two.md)`` and [real](real.md)",
            "text ``first", "[continued](continued.md)", "last`` [next](next.md)", "",
            "`unclosed [ordinary](ordinary.md)", "",
            "`<!--` [after](after.md)", "\"[quoted prose](quoted.md)\"");
        assertEquals(List.of("real.md", "next.md", "ordinary.md", "after.md", "quoted.md"),
            result.references().stream().map(LanguageNavigation.Reference::path).toList());
    }

    @Test void escapedMarkupAndIndentedFenceExamplesDoNotInventNavigationBoundaries() throws Exception {
        var result = scan("f.md", "\\[literal](literal.md) \\`[link](link.md)\\` \\![image](image.md)", "",
            "    ```", "    # Code", "# Real", "```", "    ```", "# Still code", "```", "# End");
        assertEquals(List.of("Real", "End"), result.symbols().stream().map(LanguageNavigation.Symbol::name).toList());
        assertEquals(List.of("link.md", "image.md"), result.references().stream().map(LanguageNavigation.Reference::path).toList());
    }

    @Test void longIncompleteMarkdownLinksAndHeadingWhitespaceStayWithinTheReadBudget() {
        assertTimeout(java.time.Duration.ofSeconds(5), () -> {
            assertTrue(scan("f.md", "[](<".repeat(12_000)).references().isEmpty());
            var result = scan("f.md", "# a" + " ".repeat(30_000) + "b", "# C#", "# Closing ###");
            assertEquals(3, result.symbols().size());
            assertEquals("C#", result.symbols().get(1).name());
            assertEquals("Closing", result.symbols().get(2).name());
        });
    }

    @Test void incompleteQuotedOrConcatenatedReferencesDoNotInventFileNames() throws Exception {
        assertTrue(scan("f.md", "[x](<./missing)").references().isEmpty());
        assertTrue(scan("f.sh", "source './unfinished").references().isEmpty());
        assertTrue(scan("f.sh", "source \"./one\"suffix").references().isEmpty());
    }

    @Test void headingProjectionKeepsLiteralCodeEscapesAndUnknownEntitiesAndBoundsIncompleteMarkup() throws Exception {
        var result=scan("f.md","# [Guide](guide.md)","# `a_b &amp;`", "# \\_literal\\_ &unknown;",
            "# A&NewLine;B", "# _em_ __strong__ snake_case");
        assertEquals(List.of("guide","a_b-amp","_literal_-unknown","a-b","em-strong-snake_case"),
            result.symbols().stream().map(LanguageNavigation.Symbol::anchor).toList());
        assertTimeout(java.time.Duration.ofSeconds(5),()-> {
            var limited = scan("f.md","# "+"&".repeat(60_000));
            assertTrue(limited.limited()); assertTrue(limited.symbols().isEmpty());
            assertEquals(1,scan("f.md","# "+"&".repeat(40_000)).symbols().size());
            assertEquals(1,scan("f.md","# "+"[x](".repeat(12_000)).symbols().size());
        });
    }
}
