package dev.tuink.language;

/** Quote removal for a heredoc word, before its literal body can be admitted for editing. */
final class ShellHereDocumentWord {
    record Word(String text, boolean quoted, int end) {}

    private ShellHereDocumentWord() {}

    static Word read(CharSequence line, int start) {
        var text = new StringBuilder();
        char quote = '\0';
        boolean quoted = false, present = false;
        int index = start;
        for (; index < line.length(); index++) {
            char c = line.charAt(index);
            if (text.length() >= 1024) return null;
            if (quote == '\'') {
                if (c == '\'') quote = '\0';
                else text.append(c);
            } else if (c == '\\') {
                if (index + 1 == line.length()) return null;
                char next = line.charAt(index + 1);
                // Double quotes preserve a backslash before an ordinary character.
                // Unquoted backslashes quote any following character.
                if (quote == '\0' || "$`\"\\".indexOf(next) >= 0) {
                    text.append(next); index++; quoted = present = true;
                } else text.append(c);
            } else if (quote == '"') {
                if (c == '"') quote = '\0';
                else text.append(c);
            } else if (c == '\'' || c == '"') {
                quote = c; quoted = present = true;
            } else if (" \t;|&<>()".indexOf(c) >= 0) {
                break;
            } else {
                // ANSI-C/locale quoting and compound words need their own grammar.
                // Never turn an unsupported delimiter into a guessed editable body.
                if (c == '`' || c == '$' && index + 1 < line.length()
                        && "'\"({".indexOf(line.charAt(index + 1)) >= 0) return null;
                text.append(c); present = true;
            }
        }
        return quote == '\0' && present ? new Word(text.toString(), quoted, index) : null;
    }
}
