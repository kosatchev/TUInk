package dev.tuink.core;

import dev.tuink.language.LanguageProfile;

import dev.tuink.language.LanguageProfiles;

import dev.tuink.unicode.GraphemeText;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.function.IntFunction;

/** Computes indentation choices without changing document text, view state or history. */
final class IndentationDecisions {
    private static final int ASSIST_SCAN_CODE_UNITS = 16_384;
    private final int lineCount;
    private final IntFunction<? extends CharSequence> lines;
    private final String file;
    private final int tabWidth;
    private final TabInsertMode tabInsertMode;
    private final IndentationContext syntax;
    private final java.util.function.Supplier<dev.tuink.editor.language.IndentationSummary> sharedAnalysis;
    private dev.tuink.editor.language.IndentationSummary sampled;

    IndentationDecisions(int lineCount, IntFunction<? extends CharSequence> lines, String file, int tabWidth, TabInsertMode tabInsertMode) {
        this(lineCount, lines, file, tabWidth, tabInsertMode, initialContext(lineCount, lines, file));
    }

    IndentationDecisions(int lineCount, IntFunction<? extends CharSequence> lines, String file, int tabWidth,
                         TabInsertMode tabInsertMode, IndentationContext syntax) {
        this(lineCount, lines, file, tabWidth, tabInsertMode, syntax, null);
    }

    IndentationDecisions(int lineCount, IntFunction<? extends CharSequence> lines, String file, int tabWidth,
                         TabInsertMode tabInsertMode, IndentationContext syntax,
                         java.util.function.Supplier<dev.tuink.editor.language.IndentationSummary> sharedAnalysis) {
        this.lineCount = lineCount;
        this.lines = lines;
        this.file = file;
        this.tabWidth = tabWidth;
        this.tabInsertMode = tabInsertMode;
        this.syntax = syntax;
        this.sharedAnalysis = sharedAnalysis;
    }

    private static IndentationContext initialContext(int count, IntFunction<? extends CharSequence> lines, String file) {
        IndentationContext context = new IndentationContext(lines);
        context.synchronize(0, 0, 0, count, file);
        return context;
    }

    String newLineIndent(Position cursor) {
        CharSequence line = lines.apply(cursor.line());
        int col = Math.max(0, Math.min(cursor.col(), line.length()));
        int prefixLimit = Math.min(col, IndentationContext.MAX_SCAN_CODE_UNITS);
        int leading = 0;
        while (leading < prefixLimit && Character.isWhitespace(line.charAt(leading))) {
            leading++;
        }
        if (leading == prefixLimit && col > prefixLimit) {
            return "";
        }
        int keep = Math.min(leading, col);
        String baseIndent = keep <= 0 ? "" : line.subSequence(0, keep).toString();
        String code = syntax.codeBeforeCursor(cursor.line(), col);
        if (code == null) {
            return baseIndent;
        }
        if (shouldDedentFromClosing(cursor.line(), line, col, baseIndent)) {
            baseIndent = removeUnit(baseIndent, cursor.line());
        }
        if (shouldIncreaseIndent(code)) {
            return baseIndent + unit(cursor.line(), baseIndent);
        }
        return baseIndent;
    }

    private boolean shouldDedentFromClosing(int lineIndex, CharSequence line, int col, String currentIndent) {
        if (line.length() == 0 || currentIndent.isEmpty() || !LanguageProfiles.resolve(file).bracketIndentEnabled()) {
            return false;
        }
        int safeCol = Math.max(0, Math.min(col, line.length()));
        if (safeCol <= leadingIndentLength(line, safeCol)) {
            return false;
        }
        String before = syntax.codeBeforeCursor(lineIndex, safeCol);
        if (before == null || !startsWithStandaloneClosing(before)) {
            return false;
        }
        Deque<Character> pending = new ArrayDeque<>();
        for (int index = before.length() - 1; index >= 0; index--) {
            if (isClosingBracket(before.charAt(index))) {
                pending.push(before.charAt(index));
            }
        }
        StructuralIndentLookback lookback = new StructuralIndentLookback(lineIndex, lines);
        while (lookback.previous()) {
            int previous = lookback.lineIndex();
            CharSequence text = lookback.text();
            String code = syntax.codeBeforeCursor(previous, text.length());
            // The context must prove both the lexical boundary and the
            // structural match before removing user-supplied whitespace.
            code = code == null ? null : IndentationSyntax.maskOrdinaryLiterals(code);
            if (code == null || code.indexOf('/') >= 0) {
                return false;
            }
            for (int index = code.length() - 1; index >= 0; index--) {
                char ch = code.charAt(index);
                if (isClosingBracket(ch)) {
                    pending.push(ch);
                } else if (ch == '(' || ch == '[' || ch == '{') {
                    if (pending.isEmpty() || !isMatchingPair(ch, pending.pop())) {
                        return false;
                    }
                    if (pending.isEmpty()) {
                        String openerIndent = text.subSequence(0, leadingIndentLength(text)).toString();
                        return currentIndent.length() > openerIndent.length() && currentIndent.startsWith(openerIndent)
                            && syntax.hasCertainContextBefore(previous, index);
                    }
                }
            }
        }
        return false;
    }

    private boolean shouldIncreaseIndent(String code) {
        LanguageProfile profile = LanguageProfiles.resolve(file);
        String before = code.stripTrailing();
        if (before.isEmpty()) {
            return false;
        }
        char last = before.charAt(before.length() - 1);
        if (profile.bracketIndentEnabled() && (last == '{' || last == '[' || last == '(')) {
            return true;
        }
        if (last != ':') {
            return false;
        }
        return switch (profile.colonIndentMode()) {
            case PYTHON -> isPythonBlockIntro(before);
            case YAML -> isYamlBlockIntro(before);
            default -> false;
        };
    }

    private boolean isPythonBlockIntro(String before) {
        return dev.tuink.language.LanguageEditingRules.isPythonBlockIntro(before);
    }

    private boolean isYamlBlockIntro(String before) {
        return dev.tuink.language.LanguageEditingRules.isYamlBlockIntro(before);
    }

    private boolean startsWithStandaloneClosing(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        int first = firstNonWhitespaceColumn(text, new AssistScanBudget());
        if (first >= text.length()) {
            return false;
        }
        if (!isClosingBracket(text.charAt(first))) {
            return false;
        }
        for (int i = first + 1; i < text.length(); i++) {
            char ch = text.charAt(i);
            if (Character.isWhitespace(ch)) {
                continue;
            }
            if (isClosingBracket(ch) || ch == ';' || ch == ',') {
                continue;
            }
            if (startsCommentAt(text, i)) {
                return true;
            }
            return false;
        }
        return true;
    }

    private static boolean startsCommentAt(String text, int at) {
        return text.startsWith("//", at)
            || text.startsWith("#", at)
            || text.startsWith("/*", at);
    }

    private static boolean isClosingBracket(char ch) {
        return ch == '}' || ch == ']' || ch == ')';
    }

    String unit(int lineIndex, String currentIndent) {
        return switch (tabInsertMode) {
            case ALWAYS_TAB -> "\t";
            case ALWAYS_SPACES_4 -> "    ";
            case ALWAYS_SPACES_2 -> "  ";
            case AUTO -> autoIndentUnit(lineIndex, currentIndent);
        };
    }

    private dev.tuink.editor.language.IndentationSummary analysis() {
        if (sharedAnalysis != null) return sharedAnalysis.get();
        if (sampled == null) {
            try {
                sampled = dev.tuink.language.IndentationAnalyzer.sample(dev.tuink.language.LanguageModules.detect(file,
                    lineCount == 0 ? "" : lines.apply(0)), lineCount, lines::apply, tabWidth,
                    dev.tuink.editor.storage.StorageOperation.untracked());
            } catch (java.io.IOException problem) {
                sampled = new dev.tuink.editor.language.IndentationSummary(dev.tuink.editor.language.IndentationSummary.Style.UNKNOWN,
                    dev.tuink.editor.language.IndentationSummary.Style.SPACES, 0,
                    dev.tuink.editor.language.IndentationSummary.Confidence.NONE, true, false, problem.getMessage(),
                    java.util.List.of(), java.util.Map.of());
            }
        }
        return sampled;
    }

    private String autoIndentUnit(int lineIndex, String currentIndent) {
        var observed = analysis();
        if (observed.predominantStyle() == dev.tuink.editor.language.IndentationSummary.Style.TABS
            || observed.style() == dev.tuink.editor.language.IndentationSummary.Style.NONE && currentIndent.startsWith("\t")) return "\t";
        return " ".repeat(detectIndentSize(lineIndex, currentIndent));
    }

    private int detectIndentSize(int lineIndex, String currentIndent) {
        var observed = analysis();
        var line = observed.line(lineIndex);
        if (line != null) {
            Integer local = observed.regionSteps().get(line.indent().relation().region());
            if (local != null) return local;
        }
        if (observed.step() > 1 || observed.confidentStep() > 0) return observed.step();
        return tabWidth <= 2 ? 2 : 4;
    }

    String removeUnit(String indent, int lineIndex) {
        if (indent.isEmpty()) {
            return indent;
        }
        if (tabInsertMode == TabInsertMode.ALWAYS_TAB || indent.charAt(indent.length() - 1) == '\t') {
            return indent.substring(0, indent.length() - 1);
        }
        int spacesInUnit = switch (tabInsertMode) {
            case ALWAYS_SPACES_4 -> 4;
            case ALWAYS_SPACES_2 -> 2;
            default -> detectIndentSize(lineIndex, indent);
        };
        return removeSpacesIndentUnit(indent, spacesInUnit);
    }

    private static String removeSpacesIndentUnit(String indent, int spacesInUnit) {
        if (indent.isEmpty()) {
            return indent;
        }
        int end = indent.length();
        char last = indent.charAt(end - 1);
        if (last == '\t') {
            return indent.substring(0, end - 1);
        }
        int spacesToDrop = 0;
        while (end - spacesToDrop - 1 >= 0
            && indent.charAt(end - spacesToDrop - 1) == ' '
            && spacesToDrop < spacesInUnit) {
            spacesToDrop++;
        }
        if (spacesToDrop > 0) {
            return indent.substring(0, end - spacesToDrop);
        }
        return indent.substring(0, end - 1);
    }

    /** Number of leading UTF-16 characters to remove after the triggering input has been inserted. */
    int keywordOutdent(Position cursor) {
        LanguageProfile profile = LanguageProfiles.resolve(file);
        if (!profile.keywordDedentEnabled()) {
            return 0;
        }
        int lineIndex = cursor.line();
        CharSequence line = lines.apply(lineIndex);
        int cursorCol = Math.max(0, Math.min(cursor.col(), line.length()));
        if (cursorCol > IndentationContext.MAX_SCAN_CODE_UNITS) {
            return 0;
        }
        int leading = leadingIndentLength(line, cursorCol);
        if (leading <= 0 || cursorCol <= leading) {
            return 0;
        }
        String currentIndent = line.subSequence(0, leading).toString();
        String code = syntax.codeBeforeCursor(lineIndex, cursorCol);
        if (code == null || !startsWithDedentKeyword(code, leading, cursorCol, profile)) {
            return 0;
        }
        String reduced = removeUnit(currentIndent, lineIndex);
        int drop = currentIndent.length() - reduced.length();
        String keyword = leadingKeyword(code.substring(leading));
        if (drop <= 0 || !(profile == LanguageProfile.PYTHON
            ? shouldDedentPythonClause(lineIndex, keyword, currentIndent, reduced)
            : shouldDedentCodeClause(lineIndex, keyword, currentIndent, reduced))) {
            return 0;
        }
        return drop;
    }

    private boolean shouldDedentPythonClause(int lineIndex, String keyword, String currentIndent, String reduced) {
        StructuralIndentLookback lookback = new StructuralIndentLookback(lineIndex, lines);
        while (lookback.previous()) {
            int previous = lookback.lineIndex();
            CharSequence text = lookback.text();
            String code = syntax.codeBeforeCursor(previous, text.length());
            if (code == null) {
                return false;
            }
            code = code.stripTrailing();
            if (code.isBlank()) {
                continue;
            }
            if (code == null || IndentationSyntax.maskOrdinaryLiterals(code) == null) {
                return false;
            }
            int leading = leadingIndentLength(text);
            if (leading > currentIndent.length()) {
                continue;
            }
            String indent = text.subSequence(0, leading).toString();
            if (!currentIndent.startsWith(indent) || leading < reduced.length()) {
                return false;
            }
            String header = code.substring(leading);
            String owner = leadingKeyword(header);
            if (owner.equals("async")) {
                header = header.substring(owner.length()).stripLeading();
                owner = leadingKeyword(header);
            }
            if (owner.equals("def") || owner.equals("class")) {
                return false;
            }
            int colon = pythonClauseColon(header);
            if (colon < 0 || !isPythonBlockIntro(header.substring(0, colon + 1))) {
                if (leading < currentIndent.length() || switch (owner) {
                    case "if", "elif", "else", "for", "while", "with", "try", "except", "finally" -> true;
                    default -> false;
                }) {
                    return false;
                }
                continue;
            }
            boolean compatible = switch (keyword) {
                case "elif" -> owner.equals("if") || owner.equals("elif");
                case "else" -> owner.equals("if") || owner.equals("elif") || owner.equals("for")
                    || owner.equals("while") || owner.equals("try") || owner.equals("except");
                case "except", "finally" -> owner.equals("try") || owner.equals("except");
                case "case" -> owner.equals("case") && !header.substring(owner.length()).stripLeading().startsWith("=");
                default -> false;
            };
            if (compatible) {
                // A clause aligned with its owner or an existing sibling needs no correction.
                return leading == reduced.length()
                    && syntax.hasCertainContextBefore(previous, leading);
            }
            if (!keyword.equals("finally") || !owner.equals("else") || leading != reduced.length()) {
                return false;
            }
        }
        return false;
    }

    private static int pythonClauseColon(String header) {
        return dev.tuink.language.LanguageEditingRules.pythonClauseColon(header);
    }

    private boolean shouldDedentCodeClause(int lineIndex, String keyword, String currentIndent, String reduced) {
        int closedBraces = 0;
        boolean label = keyword.equals("case") || keyword.equals("default");
        StructuralIndentLookback lookback = new StructuralIndentLookback(lineIndex, lines);
        while (lookback.previous()) {
            int previous = lookback.lineIndex();
            CharSequence text = lookback.text();
            String code = syntax.codeBeforeCursor(previous, text.length());
            if (code == null) {
                return false;
            }
            code = code.stripTrailing();
            if (code.isBlank()) {
                continue;
            }
            if (!label) {
                return text.subSequence(0, leadingIndentLength(text)).toString().equals(currentIndent)
                    && code.stripLeading().startsWith("}") && startsWithStandaloneClosing(code)
                    && shouldDedentFromClosing(previous, text, text.length(), currentIndent);
            }
            code = code == null ? null : IndentationSyntax.maskOrdinaryLiterals(code);
            if (code == null || code.indexOf('/') >= 0) {
                return false;
            }
            for (int index = code.length() - 1; index >= 0; index--) {
                if (code.charAt(index) == '}') {
                    closedBraces++;
                } else if (code.charAt(index) == '{') {
                    if (closedBraces == 0) {
                        return false;
                    }
                    closedBraces--;
                }
            }
            int leading = leadingIndentLength(text);
            if (closedBraces > 0 || leading > currentIndent.length()) {
                continue;
            }
            String indent = text.subSequence(0, leading).toString();
            if (!currentIndent.startsWith(indent) || leading < reduced.length()) {
                return false;
            }
            String owner = leadingKeyword(code.substring(leading));
            if (owner.equals("case") || owner.equals("default")) {
                return leading == reduced.length()
                    && syntax.hasCertainContextBefore(previous, leading);
            }
        }
        return false;
    }

    private static String leadingKeyword(String text) {
        int end = 0;
        while (end < text.length() && isWordChar(text.charAt(end))) {
            end++;
        }
        return text.substring(0, end);
    }

    private boolean startsWithDedentKeyword(String line, int leading, int cursorCol, LanguageProfile profile) {
        return dev.tuink.language.LanguageEditingRules.startsWithDedentKeyword(line, leading, cursorCol, profile);
    }

    private static int leadingIndentLength(CharSequence line) {
        return leadingIndentLength(line, line.length());
    }

    private static int leadingIndentLength(CharSequence line, int end) {
        int i = 0;
        while (i < end) {
            char ch = line.charAt(i);
            if (ch != ' ' && ch != '\t') {
                break;
            }
            i++;
        }
        return i;
    }

    private static int firstNonWhitespaceColumn(CharSequence line, AssistScanBudget budget) {
        for (int offset = 0; offset < line.length();) {
            if (!budget.readUnit()) return 0;
            int codePoint = Character.codePointAt(line, offset);
            int next = offset + Character.charCount(codePoint);
            if (next > offset + 1 && !budget.readUnit()) return 0;
            if (!Character.isWhitespace(codePoint)) {
                if (offset == 0) {
                    return 0;
                }
                // A combining mark can make the preceding space part of a
                // non-whitespace grapheme. Its boundary needs only this prefix;
                // segmenting the rest of a neighbouring line can be very costly.
                return GraphemeText.of(line.subSequence(0, next)).floorBoundary(offset);
            }
            offset = next;
        }
        return 0;
    }

    /** Shared across neighbouring lines, so long whitespace prefixes cannot multiply work. */
    private static final class AssistScanBudget {
        private int remaining = ASSIST_SCAN_CODE_UNITS;
        private boolean exhausted;

        private boolean readUnit() {
            if (remaining == 0) {
                exhausted = true;
                return false;
            }
            remaining--;
            return true;
        }

        private boolean exhausted() {
            return exhausted;
        }
    }

    private static boolean isMatchingPair(char left, char right) {
        return (left == '(' && right == ')')
            || (left == '[' && right == ']')
            || (left == '{' && right == '}')
            || (left == '"' && right == '"')
            || (left == '\'' && right == '\'');
    }

    private static boolean isWordChar(char ch) {
        return Character.isLetterOrDigit(ch) || ch == '_';
    }
}
