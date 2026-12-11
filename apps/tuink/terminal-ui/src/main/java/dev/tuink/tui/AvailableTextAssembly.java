package dev.tuink.tui;

import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.storage.DocumentOpenPreview;
import dev.tuink.editor.storage.DocumentReadyRange;
import dev.tuink.editor.storage.log.LogFrame;
import java.util.List;

/** Select coherent decodes before joining bounded head and tail ranges into logical rows. */
final class AvailableTextAssembly {
    private AvailableTextAssembly() {}
    private record Sources(DocumentOpenPreview preview, DocumentReadyRange ready, LogFrame live) {
        static Sources coherent(DocumentOpenPreview preview, DocumentReadyRange ready, LogFrame live) {
            if (preview != null && live != null && preview.sourceGeneration() > 0
                && preview.sourceGeneration() != live.generation()) preview = null;
            if (ready != null && live != null && ready.generation() != live.generation()) {
                ready = null;
                if (preview != null && preview.sourceGeneration() == 0) preview = null;
            }
            // A complete fallback decode can be published before the bounded live
            // window has been decoded again. Keep a coherent preview/live pair
            // until that window catches up, never join two known incompatible codecs.
            if (ready != null && live != null && AvailableText.incompatibleEncoding(ready.encodingName(), live.encodingName())) ready = null;
            if (preview != null && live != null && AvailableText.incompatibleEncoding(preview.encodingName(), live.encodingName())) preview = null;
            if (preview != null && ready != null && (preview.sourceGeneration() > 0
                    && preview.sourceGeneration() != ready.generation()
                || AvailableText.incompatibleEncoding(preview.encodingName(), ready.encodingName()))) preview = null;
            return new Sources(preview, ready, live);
        }
    }
    private record Head(ImmutableLineSource source, ImmutableLineSource indexed, long bytes,
                        Object identity, boolean withinLine) {}
    private record Tail(List<String> lines, List<Long> offsets, Object identity, long observed, long end) {}

    static AvailableText capture(DocumentOpenPreview preview, DocumentReadyRange ready, LogFrame live) {
        var sources = Sources.coherent(preview, ready, live);
        return join(sources, head(sources), tail(sources));
    }

    private static Head head(Sources sources) {
        var preview = sources.preview(); var ready = sources.ready(); var live = sources.live();
        ImmutableLineSource prefix = ready == null
            ? ImmutableLineSources.fromStringBacked(preview == null ? List.of() : preview.headLines()) : ready.source();
        ImmutableLineSource indexed = prefix;
        long bytes = ready == null ? preview == null ? 0 : Math.max(0, preview.headEndByteOffset()) : ready.readyBytes();
        if (ready != null && ready.complete() && live != null && live.observedBytes() > ready.readyBytes()
            && ready.lastLineStartByteOffset() >= 0 && prefix.lineCount() > 0) {
            prefix = ImmutableLineSources.slice(prefix, 0, prefix.lineCount() - 1);
            bytes = ready.lastLineStartByteOffset();
        }
        boolean withinLine = ready == null && preview != null
            && preview.headBoundary() == DocumentOpenPreview.HeadBoundary.WITHIN_LINE && prefix.lineCount() > 0;
        Object identity = ready != null ? ready.source().contentIdentity() : preview == null ? List.of() : preview.headLines();
        return new Head(prefix, indexed, bytes, identity, withinLine);
    }

    private static Tail tail(Sources sources) {
        var preview = sources.preview(); var ready = sources.ready(); var live = sources.live();
        List<String> bottom = live != null ? live.lines() : preview == null ? List.of() : preview.tailLines();
        List<Long> offsets = live != null ? live.lineByteOffsets() : preview == null ? List.of() : preview.tailLineByteOffsets();
        Object identity = live == null ? preview == null ? List.of() : preview.tailLines() : live;
        long observed = live != null ? live.observedBytes() : ready != null ? ready.observedBytes()
            : preview == null ? 0 : preview.observedBytes();
        return new Tail(bottom, offsets, identity, observed, live == null ? observed : live.endByteOffset());
    }

    private static AvailableText join(Sources sources, Head head, Tail tail) {
        var preview = sources.preview(); var ready = sources.ready(); var live = sources.live();
        var prefix = head.source(); var bottom = tail.lines(); var offsets = tail.offsets();
        long bytes = head.bytes(), observed = tail.observed();
        String encoding = ready != null ? ready.encodingName() : live != null && !live.encodingName().isEmpty()
            ? live.encodingName() : preview == null ? "" : preview.encodingName();
        int skip = 0;
        boolean done = ready != null && ready.complete() && bytes >= observed;
        boolean gap = !done;
        long coveredPrefixBytes = bytes;
        AvailableText.HeadExtension extension = null;
        if (done) skip = bottom.size();
        else if (!offsets.isEmpty()) {
            while (skip < bottom.size() && (offsets.get(skip) < bytes || offsets.get(skip) == bytes && head.withinLine())) {
                long end = skip + 1 < offsets.size() ? offsets.get(skip + 1) : tail.end();
                if (end > bytes) {
                    // One physical line retains its full matching context without reading or copying the prefix.
                    int from = utf16AtByteOffset(bottom.get(skip), bytes - offsets.get(skip), encoding);
                    // A character cannot straddle a byte boundary, nor a line straddle a known line start.
                    // Keep one coherent range until the other observation catches up.
                    if (from < 0 || ready != null && ready.complete() && from < bottom.get(skip).length()) {
                        if (live != null) return capture(null, null, live);
                        skip = bottom.size();
                        break;
                    }
                    if (from < bottom.get(skip).length()) {
                        prefix = new ExtendedPreviewSource(prefix, bottom.get(skip), from);
                        extension = new AvailableText.HeadExtension(tail.identity(), skip, bytes);
                    }
                    coveredPrefixBytes = end;
                }
                skip++;
            }
            if (skip > 0 || !bottom.isEmpty() && offsets.get(0) <= bytes) gap = false;
        } else if (ready == null && preview != null && !preview.headTruncated() && !preview.tailTruncated()) {
            skip = bottom.size(); gap = false; done = true;
        }
        long covered = done ? observed : skip >= bottom.size() ? coveredPrefixBytes : offsets.isEmpty() ? -1
            : coveredPrefixBytes + Math.max(0, tail.end() - Math.max(coveredPrefixBytes, offsets.get(skip)));
        return new AvailableText(prefix, ImmutableLineSources.fromStringBacked(bottom), skip, gap, done,
            ready != null ? ready.generation() : live != null ? live.generation()
                : preview != null ? Math.max(1, preview.sourceGeneration()) : 1,
            ready == null ? 1 : ready.decoderRevision(), bytes, observed,
            encoding, covered, tail.identity(), head.identity(), head.indexed(), offsets, extension);
    }

    private static int utf16AtByteOffset(String text, long bytes, String encoding) {
        boolean utf8 = encoding.equalsIgnoreCase("UTF-8");
        boolean utf16 = encoding.equalsIgnoreCase("UTF-16LE") || encoding.equalsIgnoreCase("UTF-16BE");
        long position = 0;
        int offset = 0;
        while (position < bytes && offset < text.length()) {
            int value = text.codePointAt(offset), units = Character.charCount(value);
            position += utf16 ? 2L * units : !utf8 ? 1 : value < 0x80 ? 1 : value < 0x800 ? 2 : value < 0x10000 ? 3 : 4;
            offset += units;
        }
        // A byte boundary may follow the text inside CR/LF, which logical lines omit.
        return position > bytes ? -1 : offset;
    }

}
