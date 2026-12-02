package dev.tuink.language;

import dev.tuink.editor.language.*;
import java.io.IOException;
import java.util.ArrayDeque;

/** Block and switch relationships for brace-delimited languages. */
final class BraceIndentationStructure implements IndentationStructure {
    private static final class Block {
        final String kind; final int row; final long indent; final int depth;
        boolean arm, braced;
        int armRow = -1, armDepth;
        Block(String kind, int row, long indent, int depth) { this.kind = kind; this.row = row; this.indent = indent; this.depth = depth; }
    }
    private final LanguageId language;
    private final ArrayDeque<Block> blocks = new ArrayDeque<>();
    private boolean certain = true, pendingSwitch, controlExpression;
    private int region, lineDepth, controlParentheses;
    private int pendingControl = -1;
    private String problem = "";

    BraceIndentationStructure(LanguageId language) { this.language = language; }
    private BraceIndentationStructure(BraceIndentationStructure source) {
        language = source.language;
        for (var original : source.blocks) {
            var block = new Block(original.kind, original.row, original.indent, original.depth);
            block.arm = original.arm; block.braced = original.braced;
            block.armRow = original.armRow; block.armDepth = original.armDepth;
            blocks.addLast(block);
        }
        certain = source.certain; region = source.region; lineDepth = source.lineDepth; problem = source.problem;
        pendingControl = source.pendingControl; pendingSwitch = source.pendingSwitch;
        controlExpression = source.controlExpression; controlParentheses = source.controlParentheses;
    }
    @Override public IndentationStructure copy() { return new BraceIndentationStructure(this); }
    @Override public Analysis analyze(String code, long indent, int alternate, int row, boolean continued) throws IOException {
        var relation = read(code, indent, alternate, row, continued);
        return new Analysis(code, relation, relation.depth());
    }
    IndentationRelation read(String code, long indent, int alternate, int row, boolean continued) throws IOException {
        String content = code.strip();
        if (content.isEmpty()) return relation(IndentationRole.COMMENT, braceDepth(), blocks.isEmpty() ? -1
            : blocks.peek().arm && blocks.peek().armRow >= 0 ? blocks.peek().armRow : blocks.peek().row, 0);
        if (!braceLanguage()) return IndentationRelation.unknown(IndentationRole.BLOCK);
        boolean switchBody = false;
        int controlOwner = -1, bodyAt = -1;
        if (pendingControl >= 0) {
            int at = 0;
            if (controlExpression) {
                at = code.indexOf('{');
                if (at < 0) at = code.length();
            } else {
                while (at < code.length() && controlParentheses > 0) {
                    char c = code.charAt(at++);
                    if (c == '(') controlParentheses++;
                    else if (c == ')') controlParentheses--;
                }
                while (at < code.length() && Character.isWhitespace(code.charAt(at))) at++;
            }
            if ((controlExpression || controlParentheses == 0) && at < code.length()) {
                if (code.charAt(at) != '{') uncertain("A control body without braces needs a specialized formatter", row);
                else { switchBody = pendingSwitch; controlOwner = pendingControl; bodyAt = at; }
                pendingControl = -1;
                pendingSwitch = false;
                controlExpression = false;
            }
        }
        int depth = braceDepth();
        int owner = blocks.isEmpty() ? -1 : blocks.peek().kind.equals("switch") && blocks.peek().arm ? blocks.peek().armRow : blocks.peek().row;
        var closingBlocks = blocks.iterator();
        int first = 0;
        while (first < content.length() && (content.charAt(first) == '}' || language == LanguageId.JSON && content.charAt(first) == ']')) {
            depth--; first++;
            if (closingBlocks.hasNext()) {
                var closing = closingBlocks.next(); owner = closing.row;
                if (closing.kind.equals("switch") && closing.arm && !closing.braced) depth--;
            }
            while (first < content.length() && Character.isWhitespace(content.charAt(first))) first++;
        }
        boolean switchLabel = (startsWord(content, "case") || startsWord(content, "default"))
            && !blocks.isEmpty() && blocks.peek().kind.equals("switch");
        int caseBody = -1;
        boolean label = switchLabel || namedLabel(content);
        if (switchLabel) {
            if (blocks.isEmpty() || !blocks.peek().kind.equals("switch")) uncertain("Case label has no established switch owner", row);
            else {
                var branch = blocks.peek();
                if (branch.arm && !branch.braced) depth--;
                owner = branch.row; branch.arm = true; branch.armRow = row; branch.armDepth = Math.max(0, depth);
                caseBody = code.indexOf('{');
                if (caseBody >= 0) {
                    String prefix = code.substring(0, caseBody).stripTrailing();
                    if (prefix.endsWith(":") || prefix.endsWith("->")) branch.braced = true;
                    else { uncertain("Case expression needs a specialized formatter", row); caseBody = -1; }
                } else branch.braced = false;
            }
        }
        lineDepth = Math.max(0, depth);
        var result = relation(label ? IndentationRole.OFFSET : IndentationRole.BLOCK, Math.max(0, depth), owner, 0);
        int boundary = 0;
        for (int i = 0; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '{' || language == LanguageId.JSON && c == '[') {
                push(i == caseBody ? "case-body" : c == '{' && (i == bodyAt && switchBody || controlHeader(code.substring(boundary, i).stripLeading()).equals("switch")) ? "switch" : String.valueOf(c),
                    i == bodyAt ? controlOwner : row, indent);
                boundary = i + 1;
            }
            else if (c == '}' || language == LanguageId.JSON && c == ']') {
                String expected = c == '}' ? "{" : "[";
                if (blocks.isEmpty() || !(blocks.peek().kind.equals(expected)
                    || c == '}' && (blocks.peek().kind.equals("switch") || blocks.peek().kind.equals("case-body")))) uncertain("Unmatched block delimiter", row);
                else {
                    var closed = blocks.pop();
                    if (closed.kind.equals("case-body") && !blocks.isEmpty() && blocks.peek().kind.equals("switch")) blocks.peek().braced = false;
                }
                boundary = i + 1;
            }
        }
        String header = content.startsWith("}") ? content.substring(1).stripLeading() : content;
        String control = controlHeader(header);
        if (!continued && !control.isEmpty() && pendingControl < 0 && !content.contains("{")) {
            int parentheses = 0;
            for (int at = 0; at < header.length(); at++) {
                if (header.charAt(at) == '(') parentheses++;
                else if (header.charAt(at) == ')') parentheses--;
            }
            if (parentheses > 0 || !content.endsWith(";")) {
                pendingControl = row; pendingSwitch = control.equals("switch");
                controlParentheses = parentheses;
                controlExpression = language == LanguageId.GO || language == LanguageId.RUST;
            }
        }
        return result;
    }

    @Override public int scopeDepth() { return braceDepth(); }
    @Override public java.util.Set<Integer> activeOwners() {
        var result = new java.util.HashSet<Integer>();
        for (Block block : blocks) { result.add(block.row); if (block.arm && block.armRow >= 0) result.add(block.armRow); }
        return result;
    }

    private int braceDepth() {
        int result = blocks.size();
        for (Block block : blocks) if (block.kind.equals("switch") && block.arm && !block.braced) result++;
        return result;
    }

    private boolean namedLabel(String code) {
        if (!(language == LanguageId.C || language == LanguageId.CPP || language == LanguageId.JAVA || language == LanguageId.CSHARP)) return false;
        int i = 0;
        while (i < code.length() && Character.isJavaIdentifierPart(code.charAt(i))) i++;
        return i > 0 && Character.isJavaIdentifierStart(code.charAt(0)) && i < code.length() && code.charAt(i) == ':'
            && (i + 1 >= code.length() || code.charAt(i + 1) != ':');
    }

    private static boolean startsWord(String code, String word) {
        return code.startsWith(word) && (code.length() == word.length() || !Character.isUnicodeIdentifierPart(code.charAt(word.length())));
    }

    /** A keyword-shaped property or selector is not a control statement. */
    private String controlHeader(String code) {
        if (language == LanguageId.JSON || language == LanguageId.CSS || language == LanguageId.SCSS || language == LanguageId.PROTO) return "";
        int end = 0;
        while (end < code.length() && Character.isUnicodeIdentifierPart(code.charAt(end))) end++;
        String word = code.substring(0, end);
        boolean control = switch (word) {
            case "if", "else", "for" -> true;
            case "while" -> language != LanguageId.GO;
            case "do" -> language != LanguageId.GO && language != LanguageId.RUST;
            case "switch" -> language != LanguageId.KOTLIN && language != LanguageId.RUST;
            case "catch" -> language != LanguageId.C && language != LanguageId.GO && language != LanguageId.RUST;
            case "synchronized" -> language == LanguageId.JAVA || language == LanguageId.GROOVY;
            case "select" -> language == LanguageId.GO;
            case "match" -> language == LanguageId.RUST;
            case "when" -> language == LanguageId.KOTLIN;
            case "foreach", "lock", "fixed" -> language == LanguageId.CSHARP;
            case "with" -> language == LanguageId.JAVASCRIPT;
            default -> false;
        };
        if (!control) return "";
        String tail = code.substring(end).stripLeading();
        if (tail.startsWith(":") || tail.startsWith(",") || tail.startsWith("=") || tail.startsWith("?")
            || tail.startsWith("->") || tail.startsWith("!:")) return "";
        if (word.equals("select")) return "switch";
        if (word.equals("else") || word.equals("do")) return word;
        if (language == LanguageId.GO || language == LanguageId.RUST) return word;
        if (language == LanguageId.CPP && word.equals("if")) {
            if (startsWord(tail, "constexpr")) tail = tail.substring("constexpr".length()).stripLeading();
            else if (startsWord(tail, "consteval") || tail.startsWith("!consteval")) return word;
        }
        if ((language == LanguageId.JAVASCRIPT || language == LanguageId.TYPESCRIPT) && word.equals("for") && startsWord(tail, "await"))
            tail = tail.substring("await".length()).stripLeading();
        return tail.startsWith("(") ? word : "";
    }
    private IndentationRelation relation(IndentationRole role, int depth, int owner, long offset) {
        int ownerDepth = -1;
        for (Block block : blocks) {
            if (block.row == owner) { ownerDepth = block.depth; break; }
            if (block.armRow >= 0 && block.armRow == owner) { ownerDepth = block.armDepth; break; }
        }
        return new IndentationRelation(role, region, depth, owner, ownerDepth, -1, offset, certain);
    }
    private void push(String kind, int row, long indent) throws IOException {
        if (blocks.size() >= 128) throw new IOException("Indentation structure is too deeply nested on line " + (row + 1));
        if (blocks.isEmpty()) region = row;
        blocks.push(new Block(kind, row, indent, lineDepth));
    }
    private void uncertain(String reason, int row) {
        certain = false;
        if (problem.isEmpty()) problem = reason + " on line " + (row + 1);
    }
    private boolean braceLanguage() {
        return switch (language) {
            case C, CPP, JAVA, CSHARP, JAVASCRIPT, TYPESCRIPT, GROOVY, GO, RUST, KOTLIN, PROTO, DART, CSS, SCSS, JSON -> true;
            default -> false;
        };
    }
    @Override public void finish() throws IOException {
        if (!problem.isEmpty()) throw new IOException(problem);
        if (!blocks.isEmpty()) throw new IOException("Unclosed " + blocks.peek().kind + " block on line " + (blocks.peek().row + 1));
        if (pendingControl >= 0) throw new IOException("Control body is missing after line " + (pendingControl + 1));
    }
}
