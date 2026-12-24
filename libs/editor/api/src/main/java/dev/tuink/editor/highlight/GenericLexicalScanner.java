package dev.tuink.editor.highlight;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Conservative quote/comment scanner for display-only highlighters and Markdown prose. */
public final class GenericLexicalScanner implements LexicalScanner {
    private final LexicalConfig profile;

    public GenericLexicalScanner(LexicalConfig profile) {
        this.profile = Objects.requireNonNull(profile, "profile");
    }

    @Override
    public Result scan(String line, int maxCodeUnits, State previous) {
        Objects.requireNonNull(line, "line");
        if (maxCodeUnits < 0) {
            throw new IllegalArgumentException("maxCodeUnits must be non-negative");
        }
        if (previous == State.UNKNOWN) {
            return new Result(0, previous, List.of(), List.of(), false);
        }
        int limit = Math.min(line.length(), maxCodeUnits);
        String prefix = limit == line.length() ? line : line.substring(0, limit);
        QuoteContinuationState state = previous instanceof QuoteContinuationState continuation
            ? continuation : QuoteContinuationState.NONE;
        return scanPrefix(prefix, limit == line.length(), state);
    }

    private Result scanPrefix(String line, boolean completeLine, QuoteContinuationState state) {
        int markerParen = profile.markdownNumberParen() ? markdownNumberParenIndex(line) : -1;
        boolean inBlockComment = state.inSlashBlockComment();
        boolean inHtmlComment = state.inHtmlComment();
        List<Range> ranges = new ArrayList<>();
        List<Quote> quotes = new ArrayList<>();
        int rangeStart = -1;
        int i = 0;
        while (i < line.length()) {
            Exclusion kind = inBlockComment ? Exclusion.BLOCK_COMMENT
                : inHtmlComment ? Exclusion.HTML_COMMENT : exclusionAt(line, i, markerParen);
            if (kind == Exclusion.NONE) {
                if (rangeStart >= 0) {
                    ranges.add(new Range(rangeStart, i));
                    rangeStart = -1;
                }
                i++;
                continue;
            }

            // Adjacent literals and comments share one range, even at the output limit.
            if (kind == Exclusion.QUOTE && quotes.size() == MAX_QUOTES) break;
            if (rangeStart < 0) {
                if (ranges.size() == MAX_EXCLUDED_RANGES) break;
                rangeStart = i;
            }
            switch (kind) {
                case BLOCK_COMMENT -> {
                    int end = line.indexOf("*/", inBlockComment ? i : i + 2);
                    inBlockComment = end < 0;
                    i = inBlockComment ? line.length() : end + 2;
                }
                case HTML_COMMENT -> {
                    int end = line.indexOf("-->", inHtmlComment ? i : i + 4);
                    inHtmlComment = end < 0;
                    i = inHtmlComment ? line.length() : end + 3;
                }
                case LINE_COMMENT -> i = line.length();
                case MARKER -> i++;
                case QUOTE, BACKTICK -> {
                    int end = closingQuote(line, i);
                    if (kind == Exclusion.QUOTE && (end >= 0 || completeLine)) {
                        quotes.add(new Quote(i, end));
                    }
                    i = end < 0 ? line.length() : end + 1;
                }
            }
        }
        if (rangeStart >= 0) {
            ranges.add(new Range(rangeStart, i));
        }
        QuoteContinuationState endState = inBlockComment || inHtmlComment
            ? new QuoteContinuationState(inBlockComment, inHtmlComment) : QuoteContinuationState.NONE;
        return new Result(i, endState, ranges, quotes, completeLine && i == line.length());
    }

    private enum Exclusion { NONE, BLOCK_COMMENT, HTML_COMMENT, LINE_COMMENT, MARKER, QUOTE, BACKTICK }

    private Exclusion exclusionAt(String line, int index, int markerParen) {
        return switch (line.charAt(index)) {
            case '/' -> {
                if (profile.slashLine() && line.startsWith("//", index)) yield Exclusion.LINE_COMMENT;
                if (profile.slashBlock() && line.startsWith("/*", index)) yield Exclusion.BLOCK_COMMENT;
                yield Exclusion.NONE;
            }
            case '<' -> profile.htmlBlock() && line.startsWith("<!--", index)
                ? Exclusion.HTML_COMMENT : Exclusion.NONE;
            case '-' -> profile.dashDashLine() && line.startsWith("--", index)
                ? Exclusion.LINE_COMMENT : Exclusion.NONE;
            case '#', ';' -> {
                boolean enabled = line.charAt(index) == '#' ? profile.hashLine() : profile.semicolonLine();
                yield enabled && (index == 0 || Character.isWhitespace(line.charAt(index - 1)))
                    ? Exclusion.LINE_COMMENT : Exclusion.NONE;
            }
            case ')' -> index == markerParen ? Exclusion.MARKER : Exclusion.NONE;
            case '\'' -> !isApostropheInWord(line, index) && !isEscaped(line, index)
                ? Exclusion.QUOTE : Exclusion.NONE;
            case '"' -> !isEscaped(line, index) ? Exclusion.QUOTE : Exclusion.NONE;
            case '`' -> Exclusion.BACKTICK;
            default -> Exclusion.NONE;
        };
    }

    private static int closingQuote(String line, int start) {
        char delimiter = line.charAt(start);
        for (int i = start + 1; i < line.length(); i++) {
            char ch = line.charAt(i);
            if (ch == delimiter) return i;
            if (ch == '\\') i++;
        }
        return -1;
    }

    private static int markdownNumberParenIndex(String line) {
        if (line == null || line.isEmpty()) {
            return -1;
        }
        int i = 0;
        while (i < line.length() && Character.isWhitespace(line.charAt(i))) {
            i++;
        }
        if (i >= line.length()) {
            return -1;
        }

        if (line.charAt(i) == '#') {
            int hashStart = i;
            while (i < line.length() && line.charAt(i) == '#') {
                i++;
            }
            int hashes = i - hashStart;
            if (hashes > 6) {
                return -1;
            }
            if (i >= line.length() || !Character.isWhitespace(line.charAt(i))) {
                return -1;
            }
            while (i < line.length() && Character.isWhitespace(line.charAt(i))) {
                i++;
            }
        }

        int numberStart = i;
        while (i < line.length() && Character.isDigit(line.charAt(i))) {
            i++;
        }
        if (i == numberStart || i >= line.length() || line.charAt(i) != ')') {
            return -1;
        }
        if (i + 1 < line.length() && !Character.isWhitespace(line.charAt(i + 1))) {
            return -1;
        }
        return i;
    }

    private static boolean isEscaped(String line, int index) {
        int backslashes = 0;
        for (int i = index - 1; i >= 0 && line.charAt(i) == '\\'; i--) {
            backslashes++;
        }
        return (backslashes & 1) == 1;
    }

    private static boolean isApostropheInWord(String line, int index) {
        if (index < 0 || index >= line.length() || line.charAt(index) != '\'') {
            return false;
        }
        boolean leftWord = index > 0 && Character.isLetterOrDigit(line.codePointBefore(index));
        boolean rightWord = index + 1 < line.length() && Character.isLetterOrDigit(line.codePointAt(index + 1));
        return leftWord && rightWord;
    }

    private record QuoteContinuationState(boolean inSlashBlockComment, boolean inHtmlComment) implements State {
        private static final QuoteContinuationState NONE = new QuoteContinuationState(false, false);
    }
}
