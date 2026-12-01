package dev.tuink.language;

import dev.tuink.editor.language.*;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.BitSet;

/** Bounded block relationships over lexically masked code. Unknown syntax never invents a block. */
final class IndentationStructure {
    record Analysis(String code, IndentationRelation relation, int continuationDepth) {}
    private static final class Block {
        final String kind; final int row; final long indent; final int depth;
        boolean arm, ready, header, braced;
        int patternDepth, patternStart;
        int armRow = -1, armDepth;
        Block(String kind, int row, long indent, int depth) { this.kind = kind; this.row = row; this.indent = indent; this.depth = depth; }
    }
    private final LanguageId language;
    private final ArrayDeque<Block> blocks = new ArrayDeque<>();
    private final ArrayDeque<Long> python = new ArrayDeque<>();
    private final ArrayDeque<Integer> pythonAlternate = new ArrayDeque<>();
    private final BitSet blockParentheses = new BitSet();
    private boolean pythonOpens, certain = true, conditional;
    private int arithmetic;
    private int region, pythonOwner = -1;
    private int pendingControl = -1;
    private int controlParentheses;
    private boolean pendingSwitch, controlExpression;
    private boolean shellCommand = true, shellContinued, shellTime;
    private int shellExpansion;
    private int lineDepth;
    private String problem = "";

    IndentationStructure(LanguageId language) { this.language = language; python.push(0L); pythonAlternate.push(0); }

    IndentationStructure(IndentationStructure source) {
        language = source.language;
        for (var original : source.blocks) {
            var block = new Block(original.kind, original.row, original.indent, original.depth);
            block.arm = original.arm; block.ready = original.ready;
            block.header = original.header; block.braced = original.braced;
            block.patternDepth = original.patternDepth; block.patternStart = original.patternStart;
            block.armRow = original.armRow; block.armDepth = original.armDepth;
            blocks.addLast(block);
        }
        python.addAll(source.python); pythonAlternate.addAll(source.pythonAlternate);
        blockParentheses.or(source.blockParentheses);
        pythonOpens = source.pythonOpens; certain = source.certain; conditional = source.conditional;
        arithmetic = source.arithmetic; region = source.region; pythonOwner = source.pythonOwner;
        pendingControl = source.pendingControl; pendingSwitch = source.pendingSwitch;
        controlExpression = source.controlExpression;
        shellCommand = source.shellCommand; shellContinued = source.shellContinued; shellExpansion = source.shellExpansion;
        shellTime = source.shellTime;
        controlParentheses = source.controlParentheses;
        lineDepth = source.lineDepth; problem = source.problem;
    }

    Analysis analyze(String code, long indent, int alternate, int row, boolean continued) throws IOException {
        if (language != LanguageId.SHELL) {
            var relation = read(code, indent, alternate, row, continued);
            return new Analysis(code, relation, relation.depth());
        }
        char[] masked = code.toCharArray();
        var relation = shell(code, masked, indent, row, continued);
        // Shell opens a control's scope before reading its condition/list expressions.
        return new Analysis(new String(masked), relation, shellDepth());
    }

    IndentationRelation read(String code, long indent, int alternate, int row, boolean continued) throws IOException {
        String content = code.strip();
        if (content.isEmpty()) return relation(IndentationRole.COMMENT, language == LanguageId.PYTHON || language == LanguageId.YAML
            ? python.size() - 1 : language == LanguageId.SHELL ? shellDepth() : braceDepth(), blocks.isEmpty() ? -1
                : blocks.peek().arm && blocks.peek().armRow >= 0 ? blocks.peek().armRow : blocks.peek().row, 0);
        if (language == LanguageId.PYTHON || language == LanguageId.YAML) return python(content, indent, alternate, row, continued);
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

    private IndentationRelation python(String code, long indent, int alternate, int row, boolean continued) {
        if (continued) {
            if (code.endsWith(":")) { pythonOpens = true; pythonOwner = row; }
            return relation(IndentationRole.ANCHOR, python.size() - 1, pythonOwner, 0);
        }
        if (indent > python.peek()) {
            if (!pythonOpens && language != LanguageId.YAML) uncertain("Indentation increases without a Python block opener", row);
            else if (python.size() >= 128) uncertain("Python indentation is too deeply nested", row);
            else {
                if (language == LanguageId.PYTHON && alternate <= pythonAlternate.peek()) uncertain("Ambiguous Python tabs and spaces", row);
                python.push(indent); pythonAlternate.push(alternate); if (python.size() == 2) region = pythonOwner;
            }
        } else {
            while (python.size() > 1 && indent < python.peek()) { python.pop(); pythonAlternate.pop(); }
            if (indent != python.peek()) uncertain("Python dedent does not match an existing block", row);
            else if (language == LanguageId.PYTHON && alternate != pythonAlternate.peek()) uncertain("Ambiguous Python tabs and spaces", row);
        }
        var result = relation(IndentationRole.BLOCK, python.size() - 1, pythonOwner, 0);
        pythonOpens = code.endsWith(":");
        if (pythonOpens) pythonOwner = row;
        return result;
    }

    private IndentationRelation shell(String code, char[] masked, long indent, int row, boolean continued) throws IOException {
        blockParentheses.clear();
        var tokens = ShellTokens.read(code);
        boolean command = (!shellContinued && !continued) || shellCommand;
        if (!shellContinued && !continued) shellTime = false;
        shellContinued = code.stripTrailing().endsWith("\\");
        if (tokens.isEmpty()) return relation(IndentationRole.COMMENT, shellDepth(), blocks.isEmpty() ? -1 : blocks.peek().row, 0);
        var function = command && shellExpansion == 0 && !conditional && arithmetic == 0 ? ShellTokens.function(tokens) : null;
        if (function != null && function.opening() >= 0) {
            blockParentheses.set(function.opening()); blockParentheses.set(function.closing());
        }
        String first = tokens.get(0).text();
        Block parent = blocks.peek();
        int depth = shellDepth();
        boolean closesCase = first.equals("esac") && (tokens.size() == 1 || !tokens.get(1).text().equals(")"));
        boolean branch = parent != null && parent.kind.equals("case") && parent.ready && !parent.arm && !closesCase;
        if (branch) parent.patternStart = tokens.get(0).start();
        boolean closing = !branch && command && function == null && shellExpansion == 0 && !conditional && arithmetic == 0
            && (first.equals("fi") || first.equals("done") || closesCase || first.equals("}")
                || first.equals(")") && parent != null && parent.kind.equals("("));
        if (closing) {
            depth--;
            if (parent != null && parent.arm) depth--;
        } else if (!branch && command && function == null && shellExpansion == 0 && !conditional && arithmetic == 0
            && (first.equals("else") || first.equals("elif") || first.equals("then") || first.equals("do"))) depth--;
        else if (first.equals(";;") || first.equals(";&") || first.equals(";;&")) depth--;
        lineDepth = Math.max(0, depth);
        int owner = parent == null ? -1 : parent.kind.equals("case") && parent.arm && !closesCase ? parent.armRow : parent.row;
        var result = relation(branch ? IndentationRole.OFFSET : IndentationRole.BLOCK, Math.max(0, depth), owner, 0);
        for (int at = 0; at < tokens.size(); at++) {
            var item = tokens.get(at);
            String token = item.text();
            if (function != null && at < function.end()) { command = true; continue; }
            if (token.equals("\\") && at + 1 == tokens.size()) continue;
            if (conditional || arithmetic > 0) {
                java.util.Arrays.fill(masked, item.start(), item.end(), ' ');
                if (conditional) {
                    if (token.equals("]]")) {
                        conditional = false; masked[item.start()] = ')'; masked[item.start() + 1] = ')';
                    } else if (token.equals("(") || token.equals(")")) blockParentheses.set(item.start());
                } else if (token.equals("(") || token.equals(")")) {
                    arithmetic += token.equals("(") ? 1 : -1;
                    masked[item.start()] = token.charAt(0);
                }
                if (arithmetic > 128) throw new IOException("Shell arithmetic is too deeply nested on line " + (row + 1));
                continue;
            }
            if (shellExpansion > 0) {
                if (token.equals("(")) shellExpansion++;
                else if (token.equals(")")) shellExpansion--;
                continue;
            }
            Block currentCase = blocks.peek();
            if (currentCase != null && currentCase.kind.equals("case") && !currentCase.arm) {
                if (!currentCase.ready) {
                    if (token.equals("in")) { currentCase.ready = true; currentCase.patternStart = nextToken(code, item.end()); }
                    continue;
                }
                if (token.equals("esac") && (at + 1 == tokens.size() || !tokens.get(at + 1).text().equals(")"))) {
                    pop("case", row); command = false; continue;
                }
                if (token.equals("(") && item.start() != currentCase.patternStart) currentCase.patternDepth++;
                else if (token.equals(")")) {
                    if (currentCase.patternDepth > 0) currentCase.patternDepth--;
                    else { currentCase.arm = true; currentCase.armRow = row; currentCase.armDepth = lineDepth; command = true; }
                }
                continue;
            }
            if (command && token.equals("[[") && !(currentCase != null && currentCase.header)) {
                // Expose the expression's extent to the shared continuation/closing layout.
                // Its operands remain opaque to the block parser; positions stay in original UTF-16 units.
                conditional = true; masked[item.start()] = '('; masked[item.start() + 1] = '(';
                command = false; continue;
            }
            if (token.equals("(") && at + 1 < tokens.size() && tokens.get(at + 1).text().equals("(")
                && item.end() == tokens.get(at + 1).start()
                && (command || currentCase != null && currentCase.header || item.start() > 0 && code.charAt(item.start() - 1) == '$')) {
                arithmetic = 2; at++;
                command = false; continue;
            }
            if (token.equals(";;") || token.equals(";&") || token.equals(";;&")) {
                if (!blocks.isEmpty() && blocks.peek().kind.equals("case")) {
                    blocks.peek().arm = false; blocks.peek().patternStart = nextToken(code, item.end());
                }
                command = true; continue;
            }
            if (token.equals(";") || token.equals("&") || token.equals("&&") || token.equals("||")
                || token.equals("|") || token.equals("|&")) { command = true; shellTime = false; continue; }
            if (currentCase != null && currentCase.header) {
                if (command && token.equals("do")) { currentCase.header = false; command = true; }
                else command = false;
                continue;
            }
            if (token.equals("{") || token.equals("}")) {
                if (command) {
                    if (token.equals("{")) { push("{", row, indent); command = true; }
                    else { pop("{", row); command = false; }
                }
                continue;
            }
            if (token.equals(")")) {
                if (!blocks.isEmpty() && blocks.peek().kind.equals("(")) {
                    blockParentheses.set(item.start()); pop("(", row); command = false;
                }
                continue;
            }
            if (token.equals("(")) {
                boolean expansion = item.start() > 0 && "$<>".indexOf(code.charAt(item.start() - 1)) >= 0;
                if (expansion) { shellExpansion = 1; command = false; }
                else if (command) {
                    blockParentheses.set(item.start()); push("(", row, indent); command = true;
                }
                continue;
            }
            if (command) {
                switch (token) {
                    case "time" -> { shellTime = true; continue; }
                    case "-p" -> { if (shellTime) continue; }
                    case "coproc" -> {
                        if (at + 2 < tokens.size() && !tokens.get(at + 1).operator()
                            && switch (tokens.get(at + 2).text()) { case "{", "(", "if", "for", "while", "until", "case", "select", "[[" -> true; default -> false; }) at++;
                        continue;
                    }
                    case "if" -> push("if", row, indent);
                    case "for", "select" -> { push("loop", row, indent); blocks.peek().header = true; }
                    case "while", "until" -> push("loop", row, indent);
                    case "case" -> push("case", row, indent);
                    case "fi" -> pop("if", row);
                    case "done" -> pop("loop", row);
                    case "esac" -> {
                        if (!blocks.isEmpty() && blocks.peek().kind.equals("case")) blocks.peek().arm = false;
                        pop("case", row);
                    }
                    default -> { }
                }
            }
            command = command && (token.equals("if") || token.equals("while") || token.equals("until")
                || token.equals("then") || token.equals("do") || token.equals("else") || token.equals("elif") || token.equals("!"));
        }
        shellCommand = command;
        return result;
    }

    private static int nextToken(String code, int first) {
        while (first < code.length() && ShellTokens.blank(code.charAt(first))) first++;
        return first;
    }
    boolean blockParenthesis(int column) { return blockParentheses.get(column); }
    int scopeDepth() { return language == LanguageId.SHELL ? shellDepth() : braceDepth(); }

    java.util.Set<Integer> activeOwners() {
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

    private int shellDepth() {
        int result = blocks.size();
        for (Block block : blocks) if (block.arm) result++;
        return result;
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
    private void pop(String expected, int row) {
        if (blocks.isEmpty() || !blocks.peek().kind.equals(expected)) uncertain("Unmatched " + expected + " block", row);
        else blocks.pop();
    }
    private void uncertain(String reason, int row) {
        certain = false;
        if (problem.isEmpty()) problem = reason + " on line " + (row + 1);
    }
    void finish() throws IOException {
        if (!problem.isEmpty()) throw new IOException(problem);
        if (!blocks.isEmpty()) throw new IOException("Unclosed " + blocks.peek().kind + " block on line " + (blocks.peek().row + 1));
        if (conditional || arithmetic > 0 || shellExpansion > 0) throw new IOException("Unclosed Shell conditional, arithmetic or substitution");
        if (language == LanguageId.PYTHON && pythonOpens) throw new IOException("Python block body is missing after line " + (pythonOwner + 1));
        if (pendingControl >= 0) throw new IOException("Control body is missing after line " + (pendingControl + 1));
    }
    private boolean braceLanguage() {
        return switch (language) {
            case C, CPP, JAVA, CSHARP, JAVASCRIPT, TYPESCRIPT, GROOVY, GO, RUST, KOTLIN, PROTO, DART, CSS, SCSS, JSON -> true;
            default -> false;
        };
    }
}
