package dev.tuink.language;

import dev.tuink.editor.language.LanguageId;
import java.text.Normalizer;

/** Bounded source names shared by declaration discovery and definition lookup. Offsets are UTF-16. */
public final class LanguageNames {
    private static final int MAX_LOOKUP_UNITS = 512;

    private LanguageNames() {}

    static boolean identifierStart(int value) {
        return value == '_' || Character.isUnicodeIdentifierStart(value);
    }

    static boolean identifierPart(int value) {
        return Character.isUnicodeIdentifierPart(value) && !Character.isIdentifierIgnorable(value);
    }

    static int identifierEnd(CharSequence text, int start) {
        if (start == text.length() || !identifierStart(Character.codePointAt(text, start))) return start;
        int end = start;
        while (end < text.length() && identifierPart(Character.codePointAt(text, end)))
            end += Character.charCount(Character.codePointAt(text, end));
        return end;
    }

    /** The caret may be inside a name or immediately after it; oversized names are never truncated. */
    public static String at(LanguageId language, CharSequence line, int caret) {
        int first = Math.max(0, Math.min(caret, line.length()));
        if (first > 0 && first < line.length() && Character.isLowSurrogate(line.charAt(first))
            && Character.isHighSurrogate(line.charAt(first - 1))) first--;
        int end = first;
        while (first > 0 && end - first < MAX_LOOKUP_UNITS && part(language, Character.codePointBefore(line, first)))
            first -= Character.charCount(Character.codePointBefore(line, first));
        while (end < line.length() && end - first < MAX_LOOKUP_UNITS && part(language, Character.codePointAt(line, end)))
            end += Character.charCount(Character.codePointAt(line, end));
        return end - first >= MAX_LOOKUP_UNITS ? "" : line.subSequence(first, end).toString();
    }

    /** Python compares identifiers after NFKC normalization; source names keep their spelling. */
    public static boolean matches(LanguageId language, String declaration, String lookup) {
        return declaration.equals(lookup) || language == LanguageId.PYTHON
            && Normalizer.normalize(declaration, Normalizer.Form.NFKC).equals(Normalizer.normalize(lookup, Normalizer.Form.NFKC));
    }

    private static boolean part(LanguageId language, int value) {
        if (language != LanguageId.SHELL) return identifierPart(value);
        return value > 127 || !ShellTokens.blank((char) value) && !ShellTokens.metacharacter((char) value)
            && "\"'`\\".indexOf(value) < 0;
    }
}
