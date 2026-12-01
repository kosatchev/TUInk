package dev.tuink.language;

import java.util.ArrayList;
import java.util.List;

/** Shell words are separated by metacharacters, not Java identifier boundaries. Input has literals masked. */
final class ShellTokens {
    record Token(String text, int start, int end, boolean operator) {}
    record Function(int name, int end, int opening, int closing) {}
    private static final List<String> OPERATORS = List.of(";;&", "&>>", "<<<", "<<-", ";;", ";&", "&&", "||", "|&",
        "<<", ">>", "<&", ">&", "<>", ">|", "&>");

    private ShellTokens() {}

    static List<Token> read(String code) {
        var result = new ArrayList<Token>();
        for (int at = 0; at < code.length();) {
            char c = code.charAt(at);
            if (blank(c)) { at++; continue; }
            int start = at;
            boolean operator = metacharacter(c);
            if (operator) {
                String selected = null;
                for (String value : OPERATORS) if (code.startsWith(value, at)) { selected = value; break; }
                at += selected == null ? 1 : selected.length();
            } else {
                do { at++; } while (at < code.length() && !blank(code.charAt(at)) && !metacharacter(code.charAt(at)));
            }
            result.add(new Token(code.substring(start, at), start, at, operator));
        }
        return result;
    }

    /** A declaration consumes its name even when that name is also a reserved word. */
    static Function function(List<Token> tokens) {
        if (tokens.isEmpty()) return null;
        boolean keyword = tokens.get(0).text().equals("function");
        int name = keyword ? 1 : 0;
        if (name >= tokens.size() || tokens.get(name).operator()
            || tokens.get(name).text().equals("{") || tokens.get(name).text().equals("}")) return null;
        int end = name + 1, opening = -1, closing = -1;
        if (end + 1 < tokens.size() && tokens.get(end).text().equals("(") && tokens.get(end + 1).text().equals(")")) {
            opening = tokens.get(end).start(); closing = tokens.get(end + 1).start(); end += 2;
        } else if (!keyword) return null;
        return new Function(name, end, opening, closing);
    }

    static boolean metacharacter(char value) { return ";|&<>()".indexOf(value) >= 0; }
    static boolean blank(char value) { return value == ' ' || value == '\t'; }
}
