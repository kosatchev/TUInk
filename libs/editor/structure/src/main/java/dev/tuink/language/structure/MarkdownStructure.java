package dev.tuink.language.structure;

import dev.tuink.editor.document.*;
import dev.tuink.editor.language.*;
import dev.tuink.markdown.*;
import dev.tuink.markdown.commonmark.CommonmarkMarkdownParser;
import java.io.IOException;
import java.util.*;

/** Source navigation, Notes titles and edit validation consume the same bounded Markdown semantics as Preview. */
public final class MarkdownStructure {
    public record Heading(String label, String anchor, int level, TextRange labelRange) {}
    public record Analysis(List<Heading> headings, List<LanguageNavigation.Reference> references, boolean limited) {
        public Analysis { headings = List.copyOf(headings); references = List.copyOf(references); }
    }
    private MarkdownStructure() {}
    private static void admit(DocumentSnapshot snapshot, TextReadOperation operation) throws IOException {
        operation.checkCancelled();
        // A conservative upper bound also covers temporary CommonMark nodes, not just the neutral model.
        long potentialNodes = 0;
        for (int row = 0; row < snapshot.lineCount(); row++) {
            operation.checkCancelled();
            var line = snapshot.lineText(row);
            if (!line.toString().isBlank()) potentialNodes += 4;
            for (int at = 0; at < line.length(); at++) {
                if ((at & 1023) == 0) operation.checkCancelled();
                // CommonMark syntax, entities and extensions all use ASCII punctuation. Include
                // every such character so compact lists and entity runs cannot bypass admission.
                char c = line.charAt(at);
                if (c >= '!' && c <= '/' || c >= ':' && c <= '@'
                    || c >= '[' && c <= '`' || c >= '{' && c <= '~') potentialNodes += 2;
                if (potentialNodes > StructureInput.MAX_NODES)
                    throw new StructureInput.Limit("Markdown structure analysis exceeds its potential node limit");
            }
            if (potentialNodes > StructureInput.MAX_NODES)
                throw new StructureInput.Limit("Markdown structure analysis exceeds its potential node limit");
        }
    }
    private static MarkdownDocument parse(DocumentSnapshot snapshot, TextReadOperation operation) throws IOException {
        admit(snapshot, operation);
        try {
            var result = new CommonmarkMarkdownParser().parse(snapshot,
                new ParseLimits(StructureInput.MAX_UNITS, StructureInput.MAX_NODES, StructureInput.MAX_DEPTH, 20_000), operation::cancelled);
            operation.checkCancelled(); return result;
        } catch (MarkdownParseException failure) {
            operation.checkCancelled(); throw new StructureInput.Limit("Complete Markdown structure unavailable: " + failure.getMessage());
        }
    }
    public static Analysis analyze(DocumentView view, TextReadOperation operation) throws IOException {
        return analyze(view, operation, true);
    }
    /** The caller has already separated validated metadata from the body. */
    public static Analysis analyzeBody(DocumentView view, TextReadOperation operation) throws IOException {
        return analyze(view, operation, false);
    }
    private static Analysis analyze(DocumentView view, TextReadOperation operation, boolean metadata) throws IOException {
        var captured = StructureInput.capture(view, operation, true);
        MarkdownDocument document;
        try {
            document = parse(metadata ? MarkdownSource.withoutFrontmatter(captured.snapshot()) : captured.snapshot(), operation);
        } catch (StructureInput.Limit exhausted) {
            operation.checkCancelled();
            return new Analysis(List.of(), List.of(), true);
        }
        var headings = new ArrayList<MarkdownBlock.Heading>();
        var references = new ArrayList<LanguageNavigation.Reference>();
        collect(document.blocks(), headings, references, operation);
        var labels = MarkdownNavigation.headings(document);
        var result = new ArrayList<Heading>();
        for (int index = 0; index < headings.size(); index++) {
            operation.checkCancelled(); var heading = headings.get(index); var label = labels.get(index);
            TextRange range = heading.content().isEmpty() ? heading.source()
                : new TextRange(heading.content().get(0).source().start(), heading.content().get(heading.content().size() - 1).source().end());
            result.add(new Heading(label.label(), label.anchor(), heading.level(), range));
        }
        boolean limited = captured.limited() || result.size() + references.size() > 4096;
        if (result.size() > 4096) result.subList(4096, result.size()).clear();
        int remaining = 4096 - result.size();
        if (references.size() > remaining) references.subList(remaining, references.size()).clear();
        return new Analysis(result, references, limited);
    }
    public static LanguageNavigation navigation(DocumentView view, TextReadOperation operation) throws IOException {
        var analysis = analyze(view, operation);
        var symbols = analysis.headings().stream().map(heading -> new LanguageNavigation.Symbol(heading.label(), "heading",
            heading.labelRange().start(), heading.level(), heading.anchor())).toList();
        return new LanguageNavigation(view.documentId(), view.revision(), symbols, analysis.references(), analysis.limited());
    }
    private static void collect(List<MarkdownBlock> blocks, List<MarkdownBlock.Heading> headings,
                                List<LanguageNavigation.Reference> references, TextReadOperation operation) throws IOException {
        for (var block : blocks) {
            operation.checkCancelled();
            if (block instanceof MarkdownBlock.Heading heading) { headings.add(heading); links(heading.content(), references); }
            else if (block instanceof MarkdownBlock.Paragraph paragraph) links(paragraph.content(), references);
            else if (block instanceof MarkdownBlock.Quote quote) collect(quote.blocks(), headings, references, operation);
            else if (block instanceof MarkdownBlock.ListBlock list)
                for (var item : list.items()) collect(item.blocks(), headings, references, operation);
            else if (block instanceof MarkdownBlock.Table table)
                for (var row : table.rows()) for (var cell : row.cells()) links(cell.content(), references);
        }
    }
    private static void links(List<MarkdownInline> values, List<LanguageNavigation.Reference> result) {
        for (var value : values) {
            if (value instanceof MarkdownInline.Link link) {
                // Match Preview's linkAt policy: an inner image/link is the target at its own source range.
                links(link.content(), result);
                String target = link.destination(); int hash = target.indexOf('#');
                String path = hash < 0 ? target : target.substring(0, hash);
                if (!target.isEmpty() && !path.contains(":") && !path.startsWith("//"))
                    result.add(new LanguageNavigation.Reference(path, hash < 0 ? "" : target.substring(hash + 1), link.source(), true));
            } else if (value instanceof MarkdownInline.Styled styled) links(styled.content(), result);
        }
    }
    static IndentationAssessment assess(ImmutableLineSource source, TextReadOperation operation) throws IOException {
        var snapshot = StructureInput.capture(source, operation);
        var structure = editStructure(snapshot, operation);
        var expected = structure.nodes();
        var prefixes = new HashMap<Integer, IndentationAssessment.PrefixAnchor>();
        anchors(structure, prefixes);
        return IndentationAssessment.complete(prefixes, (candidate, stop) -> {
            var actual = editStructure(StructureInput.capture(candidate, stop), stop).nodes();
            if (!expected.equals(actual)) throw new IOException("Markdown containers, links or literal data would change; indentation was kept");
        });
    }
    private static MarkdownEditStructure editStructure(DocumentSnapshot snapshot, TextReadOperation operation) throws IOException {
        admit(snapshot, operation);
        try {
            var result = new CommonmarkMarkdownParser().editStructure(snapshot,
                new ParseLimits(StructureInput.MAX_UNITS, StructureInput.MAX_NODES, StructureInput.MAX_DEPTH, 20_000), operation::cancelled);
            operation.checkCancelled(); return result;
        } catch (MarkdownParseException failure) {
            operation.checkCancelled();
            if (failure.reason() == MarkdownParseException.Reason.UNSUPPORTED) throw new StructureInput.Unsupported(failure.getMessage());
            throw new StructureInput.Limit(failure.getMessage());
        }
    }
    private static void anchors(MarkdownEditStructure structure, Map<Integer, IndentationAssessment.PrefixAnchor> result) {
        for (var container : structure.containers()) {
            if (container.items().isEmpty()) continue;
            var owner = container.items().get(0);
            // Only a compact item's syntax marker introduces a fixed offset. Ordinary list items
            // may legally start at different columns; the enclosing source range proves no marker column.
            if (owner.column() == owner.prefixColumns()) continue;
            for (var item : container.items()) if (item.position().line() > owner.position().line()
                && item.position().utf16Offset() == item.prefixUnits() && item.column() == owner.column())
                result.put(item.position().line(), new IndentationAssessment.PrefixAnchor(owner.position().line(), owner.column() - owner.prefixColumns()));
        }
    }
}
