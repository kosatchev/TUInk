package dev.tuink.language;

import dev.tuink.editor.document.*;
import dev.tuink.editor.language.*;
import java.io.IOException;
import java.util.Map;

/** Complete lexical admission is separate from sampled style/viewport analysis. */
final class IndentationIntegrity {
    private IndentationIntegrity() {}
    static IndentationAssessment assess(LanguageModule module, ImmutableLineSource source, TextReadOperation operation) throws IOException {
        var scan = module.indentation(); int tabs = Math.max(1, module.tabColumns(4));
        for (int row = 0; row < source.lineCount(); row++) {
            operation.checkCancelled(); var line = source.readLine(row, operation); int prefix = prefix(line);
            long width = width(line, prefix, tabs);
            try { scan.read(line, prefix, width, width, row); }
            catch (IOException unknown) { return unsupported(unknown, operation); }
        }
        try { scan.finish(); }
        catch (IOException unknown) { return unsupported(unknown, operation); }
        operation.checkCancelled();
        return IndentationAssessment.complete(Map.of(), (candidate, stop) -> {
            if (candidate.lineCount() != source.lineCount()) throw new IOException("Indentation must preserve logical lines");
            var original = module.indentation(); var converted = module.indentation();
            for (int row = 0; row < source.lineCount(); row++) {
                stop.checkCancelled(); var before = source.readLine(row, stop); var after = candidate.readLine(row, stop);
                int first = prefix(before), second = prefix(after);
                long beforeWidth = width(before, first, tabs), afterWidth = width(after, second, tabs);
                var facts = original.read(before, first, beforeWidth, beforeWidth, row);
                var next = converted.read(after, second, afterWidth, afterWidth, row);
                if (!sameSuffix(before, first, after, second, stop)
                    || facts.preserve() != next.preserve() || facts.literalIndent() != next.literalIndent()
                    || facts.hasCode() != next.hasCode()
                    || (facts.preserve() || next.preserve()) && !sameSuffix(before, 0, after, 0, stop))
                    throw new IOException("Indentation would change protected text on line " + (row + 1));
            }
            original.finish(); converted.finish();
        });
    }
    private static IndentationAssessment unsupported(IOException failure, TextReadOperation operation) throws IOException {
        operation.checkCancelled();
        return IndentationAssessment.refused(IndentationAssessment.Status.UNSUPPORTED,
            failure.getMessage() == null ? "Complete lexical context is unavailable" : failure.getMessage());
    }
    private static boolean sameSuffix(CharSequence before, int first, CharSequence after, int second, TextReadOperation operation) throws IOException {
        if (before.length() - first != after.length() - second) return false;
        for (int at = 0; at < before.length() - first; at++) {
            if ((at & 4095) == 0) operation.checkCancelled();
            if (before.charAt(first + at) != after.charAt(second + at)) return false;
        }
        return true;
    }
    private static int prefix(CharSequence line) {
        int end = 0; while (end < line.length() && (line.charAt(end) == ' ' || line.charAt(end) == '\t')) end++; return end;
    }
    private static long width(CharSequence line, int end, int tabs) {
        long width = 0; for (int at = 0; at < end; at++) width += line.charAt(at) == '\t' ? tabs - width % tabs : 1; return width;
    }
}
