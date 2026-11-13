package dev.tuink.core;

import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.storage.LineSeparatorSequence;
import java.util.ArrayList;
import java.util.List;

/** One composition algorithm, first counting without output allocations, then materializing admitted output. */
final class ReplacementBuilder {
    List<String> lines;
    List<String> separators;
    private final DocumentEditBudget budget;
    private final boolean materialize;
    private final boolean persistent;
    private PersistentLineBuffer pieces;
    private LineSeparatorSequence separatorPieces;
    private LineText persistentPending;
    private long persistentCopiedUnits;
    private long changedLines;
    private long completedLines;
    private long length;
    private boolean copied;
    private String wholeLine;
    private StringBuilder pending;

    private ReplacementBuilder(DocumentEditBudget budget, boolean materialize, boolean persistent) {
        this.budget = budget;
        this.materialize = materialize;
        this.persistent = persistent;
        lines = materialize ? persistent ? List.of() : new ArrayList<>() : null;
        separators = materialize ? persistent ? List.of() : new ArrayList<>() : null;
        if (materialize && persistent) {
            pieces = PersistentLineBuffer.emptyForBuilder();
            separatorPieces = LineSeparatorSequence.repeated("\n", 0);
        }
    }

    static ReplacementBuilder counting(int sourceLines) {
        return new ReplacementBuilder(DocumentEditBudget.currentHeap(sourceLines), false, false);
    }

    static ReplacementBuilder counting(TextModel model) {
        boolean persistent = model.hasPersistentStorage();
        return new ReplacementBuilder(DocumentEditBudget.currentHeap(persistent ? 0 : model.lineCount()), false, persistent);
    }

    static ReplacementBuilder counting(DocumentEditBudget budget) {
        return new ReplacementBuilder(budget, false, false);
    }

    ReplacementBuilder materializer() {
        return new ReplacementBuilder(budget.fresh(), true, persistent);
    }

    boolean persistent() { return persistent; }

    void append(CharSequence text, int start, int end) {
        if (start == end) return;
        if (persistent) {
            length = DocumentEditBudget.add(length, end - (long) start);
            persistentCopiedUnits = DocumentEditBudget.add(persistentCopiedUnits,
                text instanceof LineText ? Math.min(end - (long) start, 4L * LineText.BLOCK_SIZE) : end - (long) start);
            requirePersistentFits(length, completedLines + 1, changedLines + 1);
            if (materialize) {
                LineText fragment = LineText.of(text).subSequence(start, end);
                persistentPending = persistentPending == null ? fragment
                    : persistentPending.replace(persistentPending.length(), persistentPending.length(), fragment);
            }
            return;
        }
        boolean reuse = length == 0 && start == 0 && end == text.length();
        copied |= !reuse || text instanceof LineText line && line.cachedString() == null;
        length = DocumentEditBudget.add(length, end - (long) start);
        budget.append(length, copied);
        if (!materialize) return;
        if (reuse) {
            wholeLine = text.toString();
            return;
        }
        if (pending == null) {
            pending = new StringBuilder();
            if (wholeLine != null) {
                pending.append(wholeLine);
                wholeLine = null;
            }
        }
        pending.append(text, start, end);
    }

    void appendReplacement(ReplacementText replacement, String separator) {
        String text = replacement.text();
        if (replacement.lineBreaks() == 0) {
            append(text, 0, text.length());
            return;
        }
        if (!materialize) {
            append(text, 0, replacement.firstEnd());
            newline(separator);
            int interiorLines = replacement.lineBreaks() - 1;
            if (persistent) {
                persistentCopiedUnits = DocumentEditBudget.add(persistentCopiedUnits, replacement.interiorUnits());
                changedLines += interiorLines;
                requirePersistentFits(replacement.longestInteriorLine(), completedLines + interiorLines, changedLines);
            } else budget.finishLines(replacement.interiorUnits(), interiorLines, replacement.longestInteriorLine());
            completedLines += interiorLines;
            append(text, replacement.lastStart(), text.length());
            return;
        }
        int start = 0;
        for (int end = 0; end < text.length(); end++) {
            char character = text.charAt(end);
            if (character != '\r' && character != '\n') continue;
            append(text, start, end);
            newline(separator);
            if (character == '\r' && end + 1 < text.length() && text.charAt(end + 1) == '\n') end++;
            start = end + 1;
        }
        append(text, start, text.length());
    }

    Position position() {
        return new Position((int) completedLines, (int) length);
    }

    void newline(String separator) {
        finishLine();
        if (materialize) {
            if (persistent) {
                separatorPieces = separatorPieces.replace(separatorPieces.size(), 0,
                    LineSeparatorSequence.repeated(separator, 1));
                separators = separatorPieces;
            } else separators.add(separator);
        }
    }

    void finishLine() {
        if (persistent) {
            requirePersistentFits(length, completedLines + 1, changedLines + 1);
            if (materialize) {
                pieces.insertLineText(pieces.lineCount(), persistentPending == null ? LineText.of("") : persistentPending);
                lines = ImmutableLineSources.strings(pieces.snapshot());
            }
            completedLines++;
            changedLines++;
            length = 0;
            persistentPending = null;
            return;
        }
        budget.finishLine(length, copied);
        if (materialize) lines.add(pending == null ? wholeLine == null ? "" : wholeLine : pending.toString());
        completedLines++;
        length = 0;
        copied = false;
        pending = null;
        wholeLine = null;
    }

    /** Appends complete untouched lines and their following separators without decoding them. */
    void appendOriginalLines(ImmutableLineSource source, int from, int to, List<String> endingSeparators) {
        if (!persistent || length != 0 || persistentPending != null)
            throw new IllegalStateException("Whole source ranges require an empty persistent line");
        int count = to - from;
        if (count < 0 || endingSeparators.size() != count)
            throw new IllegalArgumentException("Source lines and separators differ");
        requirePersistentFits(0, completedLines + count, changedLines + 1);
        if (materialize && count > 0) {
            pieces.appendSourceRange(source, from, to);
            lines = ImmutableLineSources.strings(pieces.snapshot());
            separatorPieces = separatorPieces.replace(separatorPieces.size(), 0,
                LineSeparatorSequence.copyOf(endingSeparators));
            separators = separatorPieces;
        }
        completedLines += count;
    }

    private void requirePersistentFits(long longestLine, long resultLines, long changed) {
        budget.requireStagedReplacement(persistentCopiedUnits, resultLines, changed, longestLine, 0, false);
    }
}
