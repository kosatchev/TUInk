package dev.tuink.language;

import java.util.ArrayDeque;
import java.util.Deque;

/** Pure language decisions. The engine owns text reads, scan budgets and applying edits. */
public final class LanguageEditingRules {
    private LanguageEditingRules() {}

    public static boolean isPythonBlockIntro(String before) {
        if (!before.endsWith(":") || before.endsWith("::")) {
            return false;
        }
        String head = before.substring(0, before.length() - 1).strip();
        if (head.isEmpty() || head.endsWith(";")) {
            return false;
        }
        boolean async = head.startsWith("async") && head.length() > 5
            && Character.isWhitespace(head.charAt(5));
        if (async) {
            head = head.substring(5).stripLeading();
        }
        int end = 0;
        while (end < head.length() && Character.isUnicodeIdentifierPart(head.charAt(end))) {
            end++;
        }
        String keyword = head.substring(0, end);
        if (async && !keyword.equals("def") && !keyword.equals("for") && !keyword.equals("with")) {
            return false;
        }
        boolean hasExpression = end < head.length()
            && (Character.isWhitespace(head.charAt(end)) || head.charAt(end) == '(');
        return switch (keyword) {
            case "if", "elif", "for", "while", "def", "class", "with", "match", "case" -> hasExpression;
            case "except" -> end == head.length() || hasExpression || head.charAt(end) == '*';
            case "else", "try", "finally" -> end == head.length();
            default -> false;
        };
    }

    public static boolean isYamlBlockIntro(String before) {
        if (!before.endsWith(":")) {
            return false;
        }
        String head = before.substring(0, before.length() - 1).stripTrailing();
        if (head.isEmpty() || head.startsWith("#")) {
            return false;
        }
        // Allow list-style mapping items: "- key:"
        if (head.startsWith("-")) {
            head = head.substring(1).stripLeading();
            if (head.isEmpty()) {
                return false;
            }
        }
        return true;
    }

    public static int pythonClauseColon(String header) {
        char quote = 0;
        Deque<Character> brackets = new ArrayDeque<>();
        for (int index = 0; index < header.length(); index++) {
            char ch = header.charAt(index);
            if (quote != 0) {
                if (ch == '\\') {
                    index++;
                } else if (ch == quote) {
                    quote = 0;
                }
            } else if (ch == '\'' || ch == '"') {
                quote = ch;
            } else if (ch == '(' || ch == '[' || ch == '{') {
                brackets.push(ch);
            } else if (isClosingBracket(ch)) {
                if (brackets.isEmpty() || !isMatchingPair(brackets.pop(), ch)) {
                    return -1;
                }
            } else if (ch == ':' && brackets.isEmpty()) {
                return index;
            }
        }
        return -1;
    }

    public static boolean startsWithDedentKeyword(String line, int leading, int cursorCol, LanguageProfile profile) {
        int tokenEnd = leading;
        while (tokenEnd < line.length() && isWordChar(line.charAt(tokenEnd))) {
            tokenEnd++;
        }
        // A token still being typed may grow into an identifier such as "elsewhere".
        if (tokenEnd <= leading || cursorCol <= tokenEnd) {
            return false;
        }
        String keyword = line.substring(leading, tokenEnd);
        if (!profile.dedentKeywords().contains(keyword)) {
            return false;
        }
        if (profile == LanguageProfile.PYTHON && keyword.equals("case")) {
            String before = line.substring(leading, cursorCol).stripTrailing();
            return !before.substring(keyword.length()).stripLeading().startsWith("=") && isPythonBlockIntro(before);
        }
        for (int i = tokenEnd; i < cursorCol; i++) {
            char ch = line.charAt(i);
            if (!Character.isWhitespace(ch)) {
                return i == cursorCol - 1 && (ch == ':' || ch == '('
                    || (profile == LanguageProfile.GENERIC_CODE && ch == '{')
                    || (profile == LanguageProfile.PYTHON && keyword.equals("except") && ch == '*'));
            }
        }
        return true;
    }

    public static String yamlContinuationMarker(CharSequence line, int column, java.util.function.Supplier<String> context) {
        if (column > 65_536) return "";
        int leading = 0;
        while (leading < column && (line.charAt(leading) == ' ' || line.charAt(leading) == '\t')) leading++;
        if (leading + 2 > column || !(line.charAt(leading) == '-' && line.charAt(leading + 1) == ' ')) {
            return "";
        }
        String code = context.get();
        // Both the marker and the insertion point must be outside a scalar.
        // A quote can close later on this line while its initial "- " remains
        // literal; conversely, a real marker can introduce an unfinished scalar.
        if (code == null || !code.startsWith("- ", leading)) return "";
        String rest = line.subSequence(leading, column).toString();
        if (rest.startsWith("- [ ] ") || rest.startsWith("- [x] ") || rest.startsWith("- [X] ")) {
            String tail = rest.substring(6).trim();
            return tail.isEmpty() ? "" : "- [ ] ";
        }
        String tail = rest.substring(2).trim();
        return tail.isEmpty() ? "" : "- ";
    }


    private static boolean isWordChar(char ch) { return Character.isLetterOrDigit(ch) || ch == '_'; }
    private static boolean isClosingBracket(char ch) { return ch == ')' || ch == ']' || ch == '}'; }
    private static boolean isMatchingPair(char left, char right) {
        return left == '(' && right == ')' || left == '[' && right == ']' || left == '{' && right == '}';
    }
}
