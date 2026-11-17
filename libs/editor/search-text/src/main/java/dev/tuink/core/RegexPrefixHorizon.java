package dev.tuink.core;

/**
 * A conservative bound for expressions whose matches cannot inspect an arbitrary suffix.
 * This recognizes concatenated finite atoms only. Unsupported Java regex syntax keeps
 * the complete-input path; this is a proof of a bound, never an alternative regex parser.
 */
final class RegexPrefixHorizon {
    private final String expression;
    private int offset;

    private RegexPrefixHorizon(String expression) { this.expression = expression; }

    /** Maximum consumed UTF-16 units, or -1 when no bound was proved. */
    static int maximumMatchUnits(String expression) {
        return new RegexPrefixHorizon(expression).maximum();
    }

    private int maximum() {
        long maximum = 0;
        // The source still starts at zero. A start anchor therefore retains its meaning.
        if (peek('^')) offset++;
        while (offset < expression.length()) {
            int atom = atom();
            if (atom < 0) return -1;
            long repetitions = 1;
            if (peek('?')) {
                offset++;
            } else if (peek('{')) {
                offset++;
                long minimum = number();
                if (minimum < 0) return -1;
                repetitions = minimum;
                if (peek(',')) {
                    offset++;
                    repetitions = number();
                    if (repetitions < 0) return -1; // An omitted upper bound is unbounded.
                }
                if (!peek('}')) return -1;
                offset++;
            }
            maximum = Math.min(Integer.MAX_VALUE, maximum + Math.min(Integer.MAX_VALUE, atom * repetitions));
        }
        return (int) maximum;
    }

    private int atom() {
        int cp = expression.codePointAt(offset);
        offset += Character.charCount(cp);
        return switch (cp) {
            case '\\' -> escaped();
            case '[' -> characterClass();
            case '.', '^' -> cp == '.' ? 2 : -1;
            // End assertions, lookarounds, backreferences, flags, alternation and groups
            // deliberately remain opaque, including constructs with a finite match width.
            case '$', '(', ')', '|', ']', '{', '}', '?', '*', '+' -> -1;
            default -> 2;
        };
    }

    private int characterClass() {
        if (peek('^')) offset++;
        boolean content = false;
        if (peek(']')) { offset++; content = true; }
        while (offset < expression.length()) {
            int cp = expression.codePointAt(offset);
            offset += Character.charCount(cp);
            if (cp == ']') return content ? 2 : -1;
            // Java's nested/intersected classes and quoted regions use their own grammar.
            if (cp == '[' || cp == '&' || cp == '\\' && escaped() < 0) return -1;
            content = true;
        }
        return -1;
    }

    private int escaped() {
        if (offset == expression.length()) return -1;
        char escaped = expression.charAt(offset++);
        if (!Character.isLetterOrDigit(escaped)) return 2;
        return switch (escaped) {
            case 'd', 'D', 's', 'S', 'w', 'W', 'h', 'H', 'v', 'V', 't', 'n', 'r', 'f', 'a', 'e' -> 2;
            case 'u' -> hexadecimal(4) ? 2 : -1;
            case 'x' -> {
                if (!peek('{')) yield hexadecimal(2) ? 2 : -1;
                offset++;
                int start = offset;
                while (offset < expression.length() && Character.digit(expression.charAt(offset), 16) >= 0) offset++;
                if (offset == start || !peek('}')) yield -1;
                offset++;
                yield 2;
            }
            default -> -1;
        };
    }

    private boolean hexadecimal(int count) {
        for (int index = 0; index < count; index++) {
            if (offset == expression.length() || Character.digit(expression.charAt(offset++), 16) < 0) return false;
        }
        return true;
    }

    private long number() {
        int start = offset;
        long value = 0;
        while (offset < expression.length()) {
            char digit = expression.charAt(offset);
            if (digit < '0' || digit > '9') break;
            value = Math.min(Integer.MAX_VALUE, value * 10 + digit - '0');
            offset++;
        }
        return offset == start ? -1 : value;
    }

    private boolean peek(char value) {
        return offset < expression.length() && expression.charAt(offset) == value;
    }
}
