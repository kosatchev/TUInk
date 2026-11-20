package dev.tuink.tui;

import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.document.TextPosition;
import dev.tuink.editor.document.TextRange;
import dev.tuink.markdown.MarkdownBlock;
import dev.tuink.markdown.MarkdownDocument;
import dev.tuink.markdown.MarkdownInline;
import dev.tuink.markdown.MarkdownSource;
import dev.tuink.markdown.MarkdownCopy;
import java.util.List;
import java.util.ArrayList;

/** Explicit actions use source/semantic content, never terminal drawing glyphs. */
final class MarkdownPreviewActions {
    record Target(TextRange source, String text, String kind) {}
    private MarkdownPreviewActions() {}

    static Target source(MarkdownDocument document, DocumentSnapshot snapshot, int offset) {
        var range = sourceRange(document, offset);
        if (range == null || !document.documentId().equals(snapshot.documentId()) || document.revision() != snapshot.revision()) return null;
        var block = find(document.blocks(), range);
        if (block == null) return null;
        List<MarkdownInline> inline = block instanceof MarkdownBlock.Paragraph n ? n.content()
            : block instanceof MarkdownBlock.Heading n ? n.content() : List.of();
        Target embedded = inline(inline, range);
        if (embedded != null) return embedded;
        if (block instanceof MarkdownBlock.Table table) {
            for (var row : table.rows()) for (var cell : row.cells()) {
                embedded = inline(cell.content(), range);
                if (embedded != null) return embedded;
            }
        }
        if (block instanceof MarkdownBlock.Math n) return new Target(n.source(), n.expression(), "TeX");
        if (block instanceof MarkdownBlock.Mermaid n) return new Target(n.source(), n.code(), "Mermaid");
        if (block instanceof MarkdownBlock.Code n) return new Target(n.source(), n.text(), "code");
        return new Target(block.source(), MarkdownSource.text(snapshot, block.source()), "Markdown");
    }
    static String table(MarkdownDocument document, int offset) {
        var range = sourceRange(document, offset);
        var block = range == null ? null : find(document.blocks(), range);
        return block instanceof MarkdownBlock.Table table ? MarkdownCopy.tableTsv(table) : null;
    }
    enum ProjectionKind { EXACT, PARTIAL, COARSE, HIDDEN }
    /** Only ranges backed by exact character maps may be painted as the source match. */
    record ResultProjection(List<PreviewSelection.Range> ranges, int revealOffset, ProjectionKind kind, boolean zeroWidth) {
        ResultProjection { ranges = List.copyOf(ranges); }
        String notice() {
            return switch (kind) {
                case EXACT -> "";
                case PARTIAL -> "Part of this result is hidden by Markdown formatting; open Source for the full match";
                case COARSE -> "This result is inside a rendered block; open Source for the exact match";
                case HIDDEN -> "This result is hidden in Preview; open Source for the exact match";
            };
        }
    }
    /** Projects the supplied raw range only. It never searches projected text for the query. */
    static ResultProjection projectRange(MarkdownDocument document, TextRange raw) {
        var spans = new ArrayList<PreviewSelection.Range>();
        TextPosition covered = raw.start();
        boolean gap = false, coarse = false;
        int reveal = -1;
        for (var map : document.projection().mappings()) {
            if (map.start() == map.end()) continue;
            var source = map.source();
            if (map.exact() && source.start().line() == source.end().line()
                && source.end().utf16Offset() - source.start().utf16Offset() == map.end() - map.start()) {
                if (raw.isEmpty()) {
                    if (raw.start().compareTo(source.start()) >= 0 && raw.start().compareTo(source.end()) <= 0) {
                        int at = projectionBoundary(document.projection().text(), map.start()
                            + raw.start().utf16Offset() - source.start().utf16Offset());
                        return new ResultProjection(List.of(), at, ProjectionKind.EXACT, true);
                    }
                    continue;
                }
                var start = raw.start().compareTo(source.start()) >= 0 ? raw.start() : source.start();
                var end = raw.end().compareTo(source.end()) <= 0 ? raw.end() : source.end();
                if (start.compareTo(end) >= 0) continue;
                int from = map.start() + start.utf16Offset() - source.start().utf16Offset();
                int to = map.start() + end.utf16Offset() - source.start().utf16Offset();
                if (reveal < 0) reveal = from;
                if (start.compareTo(covered) > 0) gap = true;
                if (end.compareTo(covered) > 0) covered = end;
                if (!spans.isEmpty() && spans.get(spans.size() - 1).end() == from) {
                    var previous = spans.remove(spans.size() - 1); spans.add(new PreviewSelection.Range(previous.start(), to));
                } else spans.add(new PreviewSelection.Range(from, to));
            } else if (!isParagraphBreak(document, map)
                && (raw.isEmpty() ? raw.start().compareTo(source.start()) >= 0 && raw.start().compareTo(source.end()) < 0
                    : raw.start().compareTo(source.end()) < 0 && raw.end().compareTo(source.start()) > 0)) {
                coarse = true;
            }
        }
        var kind = !spans.isEmpty() ? !gap && covered.equals(raw.end()) ? ProjectionKind.EXACT : ProjectionKind.PARTIAL
            : coarse ? ProjectionKind.COARSE : ProjectionKind.HIDDEN;
        return new ResultProjection(spans, reveal < 0 ? projectionOffset(document, raw.start()) : reveal, kind, raw.isEmpty());
    }
    private static boolean isParagraphBreak(MarkdownDocument document, dev.tuink.markdown.TextProjection.Mapping mapping) {
        return !mapping.exact() && mapping.end() - mapping.start() == 1
            && mapping.start() < document.projection().text().length()
            && (document.projection().text().charAt(mapping.start()) == ' ' || document.projection().text().charAt(mapping.start()) == '\n');
    }
    /** Exact text stays linear; syntax gaps use the nearest source boundary, and embedded atoms use their start. */
    static int projectionOffset(MarkdownDocument document, TextPosition source) {
        String text = document.projection().text();
        int nearest = 0;
        long nearestLines = Long.MAX_VALUE, nearestColumns = Long.MAX_VALUE;
        boolean nearestExact = false;
        TextPosition firstSource = null, lastSource = null;
        int firstOffset = 0, lastOffset = 0;
        dev.tuink.markdown.TextProjection.Mapping coarse = null;
        for (var mapping : document.projection().mappings()) {
            if (mapping.start() == mapping.end()) continue;
            TextRange range = mapping.source();
            boolean inside = source.compareTo(range.start()) >= 0 && source.compareTo(range.end()) < 0;
            if (mapping.exact() && source.line() == range.start().line()
                && source.compareTo(range.start()) >= 0 && source.compareTo(range.end()) <= 0)
                return projectionBoundary(text, mapping.start() + source.utf16Offset() - range.start().utf16Offset());
            // CommonMark line-break nodes can inherit the entire paragraph range. They are not
            // character maps and must not pull a caret on an earlier line to its semantic break.
            if (isParagraphBreak(document, mapping)) continue;
            if (firstSource == null || range.start().compareTo(firstSource) < 0) {
                firstSource = range.start(); firstOffset = mapping.start();
            }
            if (lastSource == null || range.end().compareTo(lastSource) > 0) {
                lastSource = range.end(); lastOffset = mapping.end();
            }
            if (inside && !mapping.exact() && (coarse == null
                || range.start().compareTo(coarse.source().start()) >= 0 && range.end().compareTo(coarse.source().end()) <= 0))
                coarse = mapping;
            for (int endpoint = 0; endpoint < 2; endpoint++) {
                TextPosition candidate = endpoint == 0 ? range.start() : range.end();
                long lines = Math.abs((long) source.line() - candidate.line());
                long columns = Math.abs((long) source.utf16Offset() - candidate.utf16Offset());
                int offset = endpoint == 0 ? mapping.start() : mapping.end();
                if (lines < nearestLines || lines == nearestLines && (columns < nearestColumns
                    || columns == nearestColumns && mapping.exact() && !nearestExact)) {
                    nearest = offset; nearestLines = lines; nearestColumns = columns; nearestExact = mapping.exact();
                }
            }
        }
        if (firstSource != null && source.compareTo(firstSource) < 0) return projectionBoundary(text, firstOffset);
        if (lastSource != null && source.compareTo(lastSource) > 0) return projectionBoundary(text, lastOffset);
        return projectionBoundary(text, coarse == null ? nearest : coarse.start());
    }
    private static int projectionBoundary(String text, int offset) {
        int safe = Math.max(0, Math.min(text.length(), offset));
        if (safe > 0 && safe < text.length() && Character.isHighSurrogate(text.charAt(safe - 1))
            && Character.isLowSurrogate(text.charAt(safe))) safe--;
        return safe;
    }
    /** Maps an insertion position, retaining the end boundary of exact text mappings. */
    static TextPosition sourcePosition(MarkdownDocument document, int offset) {
        int at = Math.max(0, Math.min(document.projection().text().length(), offset));
        dev.tuink.markdown.TextProjection.Mapping preceding = null;
        for (var mapping : document.projection().mappings()) {
            if (at >= mapping.start() && at < mapping.end()) {
                var start = mapping.source().start();
                return mapping.exact() ? new TextPosition(start.line(), start.utf16Offset() + at - mapping.start()) : start;
            }
            if (mapping.end() <= at && (preceding == null || mapping.end() > preceding.end())) preceding = mapping;
        }
        if (preceding == null) return null;
        return preceding.exact() ? preceding.source().end() : preceding.source().start();
    }
    static TextRange sourceRange(MarkdownDocument document, int offset) {
        if (document.projection().text().isEmpty()) return null;
        int at = Math.max(0, Math.min(document.projection().text().length() - 1, offset));
        for (int i = at; i >= 0; i--) {
            for (var mapping : document.projection().mappings()) {
                if (i < mapping.start() || i >= mapping.end()) continue;
                TextRange range = mapping.source();
                if (mapping.exact()) {
                    var position = new dev.tuink.editor.document.TextPosition(range.start().line(),
                        range.start().utf16Offset() + i - mapping.start());
                    return new TextRange(position, position);
                }
                return range;
            }
        }
        return null;
    }
    private static MarkdownBlock find(List<MarkdownBlock> blocks, TextRange range) {
        for (var block : blocks) {
            if (!contains(block.source(), range)) continue;
            if (block instanceof MarkdownBlock.Quote n) {
                var child = find(n.blocks(), range); if (child != null) return child;
            } else if (block instanceof MarkdownBlock.ListBlock n) {
                for (var item : n.items()) { var child = find(item.blocks(), range); if (child != null) return child; }
            }
            return block;
        }
        return null;
    }
    private static Target inline(List<MarkdownInline> inlines, TextRange range) {
        for (var inline : inlines) {
            if (!contains(inline.source(), range)) continue;
            if (inline instanceof MarkdownInline.Math n) return new Target(n.source(), n.expression(), "TeX");
            if (inline instanceof MarkdownInline.Code n) return new Target(n.source(), n.text(), "code");
            if (inline instanceof MarkdownInline.Styled n) { var child = inline(n.content(), range); if (child != null) return child; }
            if (inline instanceof MarkdownInline.Link n) { var child = inline(n.content(), range); if (child != null) return child; }
        }
        return null;
    }
    private static boolean contains(TextRange outer, TextRange inner) {
        return outer.start().compareTo(inner.start()) <= 0 && outer.end().compareTo(inner.end()) >= 0;
    }
}
