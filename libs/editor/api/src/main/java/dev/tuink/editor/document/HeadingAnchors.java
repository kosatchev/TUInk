package dev.tuink.editor.document;

/** Shared Unicode anchor policy for document headings; callers supply projected inline text. */
public final class HeadingAnchors {
    private HeadingAnchors() {}

    public static String slug(String heading) {
        var result = new StringBuilder();
        heading.strip().toLowerCase(java.util.Locale.ROOT).codePoints().forEach(codepoint -> {
            int type = Character.getType(codepoint);
            if (Character.isLetterOrDigit(codepoint) || codepoint == '-' || codepoint == '_'
                || type == Character.NON_SPACING_MARK || type == Character.COMBINING_SPACING_MARK)
                result.appendCodePoint(codepoint);
            else if (Character.isWhitespace(codepoint)) result.append('-');
        });
        return result.toString();
    }
}
