package dev.tuink.language;

import java.util.Arrays;
import java.util.Locale;

/** Bounded Python string boundaries, including PEP 701 replacement fields. String prefixes never become editable data. */
public final class PythonStrings {
    private static final int MAX_DEPTH = 128;
    public sealed interface Context permits Quoted, Expression, Format {
        Context parent();
        int depth();
    }
    public record Quoted(char quote, int length, boolean formatted, boolean raw, Context parent, int depth) implements Context {}
    public record Bracket(char closing, Bracket parent, int depth) {}
    public record Expression(Bracket brackets, boolean converted, Context parent, int depth) implements Context {}
    public record Format(Context parent, int depth) implements Context {}
    private record Prefix(boolean formatted, boolean raw, int start) {}
    private PythonStrings() {}
    static int weight(Context context) {
        return context == null ? 0 : context.depth() + (context instanceof Expression expression && expression.brackets() != null ? expression.brackets().depth() : 0);
    }

    static IndentationLexer.Result scan(CharSequence text, int end, IndentationLexer.State before, boolean produceCode) {
        Context context = before.python();
        // Python resets both indentation columns at a form feed. ASCII prefix widths cannot
        // prove that layout; changing neighbouring lines can silently change its block owner.
        if (context == null) for (int at = 0; at < end; at++) {
            char c = text.charAt(at);
            if (c == '\f') return null;
            if (c != ' ' && c != '\t') break;
        }
        char[] code = produceCode ? text.subSequence(0, end).toString().toCharArray() : null;
        boolean continued = false;
        boolean certain = before.certainPrefix();
        for (int at = 0; at < end;) {
            int start = at;
            char c = text.charAt(at);
            if (context instanceof Quoted quoted) {
                if (matches(text, at, end, quoted.quote(), quoted.length())) {
                    at += quoted.length(); context = quoted.parent();
                } else if (c == '\\') {
                    continued = at + 1 == end;
                    if (quoted.formatted() && at + 1 < end && (text.charAt(at + 1) == '{' || text.charAt(at + 1) == '}')) at++;
                    else if (quoted.formatted() && !quoted.raw() && at + 2 < end && text.charAt(at + 1) == 'N' && text.charAt(at + 2) == '{') {
                        at += 3; while (at < end && text.charAt(at) != '}') at++;
                        if (at == end) return null;
                        at++;
                    } else at = Math.min(end, at + 2);
                } else if (quoted.formatted() && (c == '{' || c == '}')) {
                    if (at + 1 < end && text.charAt(at + 1) == c) at += 2;
                    else if (c == '}') return null;
                    else { context = new Expression(null, false, quoted, quoted.depth() + 1); at++; }
                } else at++;
                mask(code, start, at);
            } else if (context instanceof Format format) {
                if (c == '{') context = new Expression(null, false, format, format.depth() + 1);
                else if (c == '}') context = format.parent().parent();
                mask(code, at, ++at);
            } else {
                Expression expression = context instanceof Expression value ? value : null;
                if (c == '#') { mask(code, at, end); break; }
                if (c == '\'' || c == '"') {
                    Prefix prefix = prefix(text, at);
                    if (prefix == null) return null;
                    int length = matches(text, at, end, c, 3) ? 3 : 1;
                    context = new Quoted(c, length, prefix.formatted(), prefix.raw(), context, weight(context) + 1);
                    at += length; mask(code, prefix.start(), at);
                    if (expression == null && code != null) code[start] = '0';
                } else if (expression != null) {
                    if (c == '`') return null;
                    if (expression.converted() && c != ':' && c != '}' && !Character.isWhitespace(c)) return null;
                    Bracket brackets = expression.brackets();
                    if (c == '(' || c == '[' || c == '{') {
                        char close = c == '(' ? ')' : c == '[' ? ']' : '}';
                        brackets = new Bracket(close, brackets, brackets == null ? 1 : brackets.depth() + 1);
                        if (brackets.depth() + expression.depth() > MAX_DEPTH) return null;
                        context = new Expression(brackets, expression.converted(), expression.parent(), expression.depth());
                    } else if (c == ')' || c == ']' || c == '}') {
                        if (brackets != null) {
                            if (brackets.closing() != c) return null;
                            context = new Expression(brackets.parent(), expression.converted(), expression.parent(), expression.depth());
                        } else if (c == '}') context = expression.parent();
                        else return null;
                    } else if (c == ':' && brackets == null) context = new Format(expression, expression.depth() + 1);
                    else if (c == '!' && brackets == null && (at + 1 == end || text.charAt(at + 1) != '=')) {
                        if (expression.converted() || at + 1 == end || "rsa".indexOf(text.charAt(at + 1)) < 0) return null;
                        mask(code, at, at + 2); at++;
                        context = new Expression(null, true, expression.parent(), expression.depth());
                    }
                    mask(code, start, ++at);
                } else {
                    if (c == '`') return null;
                    if (c == '\\') certain = false;
                    at++;
                }
            }
            if (weight(context) > MAX_DEPTH) return null;
        }
        boolean atCode = context == null;
        if (context instanceof Quoted quoted && quoted.length() == 1 && !continued) {
            if (quoted.parent() != null) return null;
            context = null; certain = false; // Recover only for interactive analysis; full admission rejects this line.
        }
        var state = new IndentationLexer.State(context == null ? IndentationLexer.Kind.CODE : IndentationLexer.Kind.QUOTE,
            "", false, false, context != null, 0, 0, null, null, true, false, certain,
            ShellHereDocuments.State.EMPTY, context);
        return new IndentationLexer.Result(state, atCode, code == null ? null : new String(code));
    }
    private static Prefix prefix(CharSequence text, int quote) {
        int start = quote;
        while (start > 0 && Character.isUnicodeIdentifierPart(text.charAt(start - 1))) start--;
        String value = text.subSequence(start, quote).toString().toLowerCase(Locale.ROOT);
        if (!switch (value) { case "", "r", "u", "b", "br", "rb", "f", "fr", "rf" -> true; default -> false; }) return null;
        return new Prefix(value.indexOf('f') >= 0, value.indexOf('r') >= 0, start);
    }
    private static boolean matches(CharSequence text, int at, int end, char quote, int count) {
        if (at + count > end) return false;
        for (int index = 0; index < count; index++) if (text.charAt(at + index) != quote) return false;
        return true;
    }
    private static void mask(char[] code, int start, int end) { if (code != null) Arrays.fill(code, start, end, ' '); }
}
