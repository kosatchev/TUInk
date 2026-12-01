package dev.tuink.core;

import dev.tuink.editor.format.IndentationPolicy;
import dev.tuink.editor.language.*;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.language.IndentationAlignmentPlan;
import java.io.IOException;

/** Resolves a proved token or continuation level, never an arbitrary inherited prefix. */
final class IndentationAnchorLayout {
    record Result(long width, long structural, long sourceWidth) {}

    static Result resolve(LanguageModule.LineIndent facts, IndentationAlignmentPlan peers, CharSequence line,
            long width, int end, CharSequence oldOwner, CharSequence newOwner, long canonicalOwner,
            int sourceStep, int targetStep, int inputTabs, int outputTabs, int displayTabs,
            IndentationPolicy policy, int row, StorageOperation operation) throws IOException {
        var hint = facts.alignment();
        int oldEnd = prefix(oldOwner), newEnd = prefix(newOwner);
        long oldWidth = columns(oldOwner, oldEnd, inputTabs), newWidth = columns(newOwner, newEnd, outputTabs);
        long oldDisplay = columns(oldOwner, oldEnd, displayTabs), newDisplay = columns(newOwner, newEnd, displayTabs);
        long actualDisplay = columns(line, end, displayTabs);
        long ownerTabs = 0;
        if (policy == IndentationPolicy.TABS) while (ownerTabs < newEnd && newOwner.charAt((int) ownerTabs) == '\t') ownerTabs++;
        long oldToken = token(oldOwner, oldEnd, hint.tokenUtf16(), oldDisplay, displayTabs, operation);
        long newToken = token(oldOwner, oldEnd, hint.tokenUtf16(), newDisplay, displayTabs, operation);
        boolean closing = hint.kind() == IndentationAlignment.Kind.CLOSING;
        long delta = width - oldWidth;
        boolean hanging = !closing && delta >= sourceStep && (delta == sourceStep
            || peers.repeatedPrefix(facts, width));
        boolean token = oldToken >= 0 && actualDisplay == oldToken;
        if (hint.kind() == IndentationAlignment.Kind.HANGING && hanging) token = false;
        if (!closing && !token && hanging) {
            long units = delta / sourceStep, extra = delta % sourceStep;
            return new Result(newWidth + units * targetStep + extra,
                (policy == IndentationPolicy.TABS ? ownerTabs * outputTabs : newWidth) + units * targetStep,
                canonicalOwner + units * sourceStep + extra);
        }
        if (closing && !token) return new Result(newWidth, policy == IndentationPolicy.TABS ? ownerTabs * outputTabs : newWidth, canonicalOwner);
        if (!token && hint.kind() == IndentationAlignment.Kind.HANGING) return new Result(newWidth + targetStep,
            (policy == IndentationPolicy.TABS ? ownerTabs * outputTabs : newWidth) + targetStep, canonicalOwner + sourceStep);
        if (oldToken < 0 || newToken < 0) throw new IOException("Cannot establish the alignment column on line " + (row + 1));
        long extra = actualDisplay > oldToken && peers.repeatedPrefix(facts, width) ? actualDisplay - oldToken : 0;
        long desired = newToken + extra;
        long alignedTabs = Math.min(ownerTabs, desired / displayTabs);
        long structural = alignedTabs * outputTabs;
        long source = inputTabs == displayTabs ? token(oldOwner, oldEnd, hint.tokenUtf16(), canonicalOwner, inputTabs, operation) + extra : width;
        return new Result(structural + desired - alignedTabs * displayTabs, structural, source);
    }

    private static int prefix(CharSequence line) {
        int result = 0;
        while (result < line.length() && (line.charAt(result) == ' ' || line.charAt(result) == '\t')) result++;
        return result;
    }
    private static long columns(CharSequence line, int end, int tabs) {
        long result = 0;
        for (int i = 0; i < end; i++) result += line.charAt(i) == '\t' ? tabs - result % tabs : 1;
        return result;
    }
    private static long token(CharSequence line, int prefix, int token, long column, int tabs, StorageOperation operation) throws IOException {
        if (token < prefix || token > line.length()) return -1;
        for (int i = prefix; i < token; i++) {
            if ((i & 4095) == 0) operation.checkCancelled();
            char c = line.charAt(i);
            if (c >= 128 || Character.isISOControl(c) && c != '\t') return -1;
            column += c == '\t' ? tabs - column % tabs : 1;
        }
        return column;
    }
}
