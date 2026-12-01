package dev.tuink.language;

/** Admission for one-line parameter words whose contents cannot open another shell grammar. */
final class ShellParameterExpansion {
    private ShellParameterExpansion() {}

    static int end(CharSequence text, int start, int limit) {
        for (int at = start + 2; at < limit; at++) {
            char c = text.charAt(at);
            if (c == '}') return at + 1;
            // Nested expansions, quote removal and escaped braces require their own
            // parser. A guessed closing brace must never authorize a heredoc boundary.
            if (c == '$' || c == '`' || c == '\'' || c == '"' || c == '\\' || c == '{') return -1;
        }
        return -1;
    }
}
