package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.editor.document.*;
import dev.tuink.editor.language.LanguageNavigation;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.language.LanguageModules;
import dev.tuink.markdown.commonmark.CommonmarkMarkdownParser;
import java.util.List;
import org.junit.jupiter.api.Test;

class MarkdownNavigationParityTest {
    @Test void boundedGrammarCorpusUsesOneNavigationModel() throws Exception {
        for (var sample : dev.tuink.verification.SemanticCorpus.markdownNavigation()) {
            var snapshot = new DocumentSnapshot(new DocumentId("navigation-corpus"), 1, List.of(sample.text().split("\n", -1)));
            var source = LanguageModules.forFileName("note.md").navigation(snapshot, StorageOperation.untracked());
            var document = new CommonmarkMarkdownParser().parse(dev.tuink.markdown.MarkdownSource.withoutFrontmatter(snapshot));
            var preview = dev.tuink.markdown.MarkdownNavigation.headings(document);
            assertFalse(source.limited(), sample.id());
            assertEquals(preview.stream().map(dev.tuink.markdown.MarkdownNavigation.Heading::anchor).toList(),
                source.symbols().stream().map(LanguageNavigation.Symbol::anchor).toList(), sample.id());
            assertEquals(preview.stream().map(dev.tuink.markdown.MarkdownNavigation.Heading::label).toList(),
                source.symbols().stream().map(LanguageNavigation.Symbol::name).toList(), sample.id());
            assertEquals(preview.stream().map(heading -> heading.source().start().line()).toList(),
                source.symbols().stream().map(symbol -> symbol.position().line()).toList(), sample.id());
            var expectedLinks = new java.util.HashSet<ReferenceKey>();
            collectLinks(document.blocks(), expectedLinks);
            assertEquals(expectedLinks, source.references().stream().map(reference -> new ReferenceKey(reference.range(),
                reference.path(), reference.anchor())).collect(java.util.stream.Collectors.toSet()), sample.id());
        }
    }
    private record ReferenceKey(TextRange range, String path, String anchor) {}
    private static void collectLinks(List<dev.tuink.markdown.MarkdownBlock> blocks, java.util.Set<ReferenceKey> links) {
        for (var block : blocks) {
            if (block instanceof dev.tuink.markdown.MarkdownBlock.Heading heading) collectInlines(heading.content(), links);
            else if (block instanceof dev.tuink.markdown.MarkdownBlock.Paragraph paragraph) collectInlines(paragraph.content(), links);
            else if (block instanceof dev.tuink.markdown.MarkdownBlock.Quote quote) collectLinks(quote.blocks(), links);
            else if (block instanceof dev.tuink.markdown.MarkdownBlock.ListBlock list)
                for (var item : list.items()) collectLinks(item.blocks(), links);
            else if (block instanceof dev.tuink.markdown.MarkdownBlock.Table table)
                for (var row : table.rows()) for (var cell : row.cells()) collectInlines(cell.content(), links);
        }
    }
    private static void collectInlines(List<dev.tuink.markdown.MarkdownInline> inlines, java.util.Set<ReferenceKey> links) {
        for (var inline : inlines) {
            if (inline instanceof dev.tuink.markdown.MarkdownInline.Link link) {
                String target = link.destination(); int hash = target.indexOf('#');
                String path = hash < 0 ? target : target.substring(0, hash);
                if (!target.isEmpty() && !path.contains(":") && !path.startsWith("//"))
                    links.add(new ReferenceKey(link.source(), path, hash < 0 ? "" : target.substring(hash + 1)));
                collectInlines(link.content(), links);
            } else if (inline instanceof dev.tuink.markdown.MarkdownInline.Styled styled) collectInlines(styled.content(), links);
        }
    }
    @Test void containerAndMultilineHeadingsUseTheSameAnchorsAsPreview() throws Exception {
        var lines = List.of("> # Repeated", "", "- # Repeated", "", "123. > ## Repeated", "", "# Repeated",
            "", "First line", "second line", "===", "", "> Quoted first", "> quoted second", "> ---", "",
            "- Listed first", "  listed second", "  ===", "", "- ```", "  # Hidden", "  ```", "  # Visible",
            "", "> ~~~", "> # Hidden", "> ~~~", "", "#", "# ", "# Final",
            "", "First", "    second", "===", "", "> ```", "> code", "", "> # Visible again",
            "", "- First", "second", "===", "", "> First", "second", "===");
        var snapshot = new DocumentSnapshot(new DocumentId("heading-container-parity"), 7, lines);
        var source = LanguageModules.forFileName("note.md").navigation(snapshot, StorageOperation.untracked());
        var preview = dev.tuink.markdown.MarkdownNavigation.headings(new CommonmarkMarkdownParser().parse(snapshot));
        assertEquals(preview.stream().map(dev.tuink.markdown.MarkdownNavigation.Heading::label).toList(),
            source.symbols().stream().map(LanguageNavigation.Symbol::name).toList());
        assertEquals(preview.stream().map(dev.tuink.markdown.MarkdownNavigation.Heading::anchor).toList(),
            source.symbols().stream().map(LanguageNavigation.Symbol::anchor).toList());
    }

    @Test void theCompleteNamedEntityTableUsesTheSameAnchorsAsPreview() throws Exception {
        List<String> lines;
        try(var input=LanguageModules.class.getResourceAsStream("html-entities.txt")) {
            assertNotNull(input);
            try(var reader=new java.io.BufferedReader(new java.io.InputStreamReader(input,java.nio.charset.StandardCharsets.UTF_8))) {
                lines=reader.lines().filter(line->!line.startsWith("#")&&line.indexOf('=')>0)
                    .map(line->"# &"+line.substring(0,line.indexOf('='))+";").toList();
            }
        }
        assertTrue(lines.size()>2000);
        var snapshot=new DocumentSnapshot(new DocumentId("heading-entity-parity"),7,lines);
        var source=LanguageModules.forFileName("note.md").navigation(snapshot,StorageOperation.untracked());
        var preview=dev.tuink.markdown.MarkdownNavigation.headings(new CommonmarkMarkdownParser().parse(snapshot));
        assertEquals(preview.stream().map(dev.tuink.markdown.MarkdownNavigation.Heading::anchor).toList(),
            source.symbols().stream().map(LanguageNavigation.Symbol::anchor).toList());
    }
    @Test void referenceStyleHeadingLinksUseDefinitionsFollowingTheHeadings() throws Exception {
        var lines=List.of("# [Guide][intro]", "# [Guide][]", "# [Shortcut]", "# [Unresolved][missing]", "",
            "[INTRO]: guide.md", "[guide]: other.md", "[shortcut]: shortcut.md");
        var snapshot=new DocumentSnapshot(new DocumentId("heading-reference-parity"),7,lines);
        var source=LanguageModules.forFileName("note.md").navigation(snapshot,StorageOperation.untracked());
        var preview=dev.tuink.markdown.MarkdownNavigation.headings(new CommonmarkMarkdownParser().parse(snapshot));
        assertEquals(preview.stream().map(dev.tuink.markdown.MarkdownNavigation.Heading::anchor).toList(),
            source.symbols().stream().map(LanguageNavigation.Symbol::anchor).toList());
    }
    @Test void linkTitlesAndLiteralHtmlDoNotBecomeHeadingLabelMarkup() throws Exception {
        var lines=List.of("# [Guide](guide.md \"title) suffix\")", "# [Guide](<guide(with-parens).md> 'title) suffix')",
            "# <a title=\"[Guide](path)\">Title</a>", "# <https://example.test/a_b?q=&amp;>",
            "# [**Guide**](guide.md) and `literal _name_`", "# ___emphasis___ and _single_ and \\_escaped\\_");
        var snapshot=new DocumentSnapshot(new DocumentId("heading-inline-parity"),7,lines);
        var source=LanguageModules.forFileName("note.md").navigation(snapshot,StorageOperation.untracked());
        var preview=dev.tuink.markdown.MarkdownNavigation.headings(new CommonmarkMarkdownParser().parse(snapshot));
        assertEquals(preview.stream().map(dev.tuink.markdown.MarkdownNavigation.Heading::anchor).toList(),
            source.symbols().stream().map(LanguageNavigation.Symbol::anchor).toList());
    }
    @Test void sourceAndPreviewResolveTheSameVisibleHeadingAnchors() throws Exception {
        var lines=List.of("# [Guide](guide.md)","# A &amp; B","# &#x41; &#66; &Aacute; &NotEqualTilde;",
            "# **Bold** and _emphasis_ and __strong__", "# snake_case and snake__case",
            "# `code_name &amp; [literal](path)`", "# ![Image *label*](image.png)",
            "# [Nested **label**](path(with-parens).md)", "# Cafe\u0301\tTitle", "# [Guide](other.md)",
            "# [Guide](other.md)", "# Guide-1", "# \\_literal\\_", "Setext [Guide](guide.md)","===");
        var snapshot=new DocumentSnapshot(new DocumentId("heading-parity"),7,lines);
        var source=LanguageModules.forFileName("note.md").navigation(snapshot,StorageOperation.untracked());
        var preview=dev.tuink.markdown.MarkdownNavigation.headings(new CommonmarkMarkdownParser().parse(snapshot));
        assertEquals(preview.stream().map(dev.tuink.markdown.MarkdownNavigation.Heading::anchor).toList(),
            source.symbols().stream().map(LanguageNavigation.Symbol::anchor).toList());
        assertEquals(List.of("guide","a--b","a-b-á-\u0338","bold-and-emphasis-and-strong","snake_case-and-snake__case",
            "code_name-amp-literalpath","image-label","nested-label","cafe\u0301-title","guide-1","guide-2",
            "guide-1-1","_literal_","setext-guide"),source.symbols().stream().map(LanguageNavigation.Symbol::anchor).toList());
        assertEquals(new TextPosition(0,2),source.symbols().getFirst().position());
    }
}
