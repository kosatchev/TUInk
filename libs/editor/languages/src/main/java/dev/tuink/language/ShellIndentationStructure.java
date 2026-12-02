package dev.tuink.language;

import dev.tuink.editor.language.*;
import java.io.IOException;
import java.util.ArrayDeque;

import java.util.BitSet;

/** Shell command boundaries, case arms and control blocks. */
final class ShellIndentationStructure implements IndentationStructure {
    private static final class Block {
        final String kind; final int row; final long indent; final int depth;
        boolean arm, ready, header;
        int patternDepth, patternStart;
        int armRow = -1, armDepth;
        Block(String kind, int row, long indent, int depth) { this.kind = kind; this.row = row; this.indent = indent; this.depth = depth; }
    }
    private final ArrayDeque<Block> blocks = new ArrayDeque<>();
    private final BitSet blockParentheses = new BitSet();
    private boolean certain = true, conditional;
    private boolean shellCommand = true, shellContinued, shellTime;
    private int arithmetic, shellExpansion, region, lineDepth;
    private String problem = "";

    ShellIndentationStructure() {}
    private ShellIndentationStructure(ShellIndentationStructure source) {
        for (var original : source.blocks) {
            var block = new Block(original.kind, original.row, original.indent, original.depth);
            block.arm = original.arm; block.ready = original.ready;
            block.header = original.header;
            block.patternDepth = original.patternDepth; block.patternStart = original.patternStart;
            block.armRow = original.armRow; block.armDepth = original.armDepth;
            blocks.addLast(block);
        }
        blockParentheses.or(source.blockParentheses);
        certain = source.certain; conditional = source.conditional; arithmetic = source.arithmetic;
        shellCommand = source.shellCommand; shellContinued = source.shellContinued; shellTime = source.shellTime;
        shellExpansion = source.shellExpansion; region = source.region; lineDepth = source.lineDepth; problem = source.problem;
    }
    @Override public IndentationStructure copy() { return new ShellIndentationStructure(this); }
    @Override public Analysis analyze(String code, long indent, int alternate, int row, boolean continued) throws IOException {
        char[] masked = code.toCharArray();
        var relation = shell(code, masked, indent, row, continued);
        // Shell opens a control's scope before reading its condition/list expressions.
        return new Analysis(new String(masked), relation, shellDepth());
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
    @Override public boolean blockParenthesis(int column) { return blockParentheses.get(column); }
    @Override public int scopeDepth() { return shellDepth(); }
    @Override public java.util.Set<Integer> activeOwners() {
        var result = new java.util.HashSet<Integer>();
        for (Block block : blocks) { result.add(block.row); if (block.arm && block.armRow >= 0) result.add(block.armRow); }
        return result;
    }

    private int shellDepth() {
        int result = blocks.size();
        for (Block block : blocks) if (block.arm) result++;
        return result;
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
    @Override public void finish() throws IOException {
        if (!problem.isEmpty()) throw new IOException(problem);
        if (!blocks.isEmpty()) throw new IOException("Unclosed " + blocks.peek().kind + " block on line " + (blocks.peek().row + 1));
        if (conditional || arithmetic > 0 || shellExpansion > 0) throw new IOException("Unclosed Shell conditional, arithmetic or substitution");
    }
}
