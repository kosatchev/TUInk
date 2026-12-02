package dev.tuink.language;

import dev.tuink.editor.language.*;
import java.io.IOException;
import java.util.ArrayDeque;

/** Indentation stacks for Python and YAML, independent of brace and Shell state. */
final class PythonIndentationStructure implements IndentationStructure {
    private final LanguageId language;
    private final ArrayDeque<Long> python = new ArrayDeque<>();
    private final ArrayDeque<Integer> pythonAlternate = new ArrayDeque<>();
    private boolean pythonOpens, certain = true;
    private int region, pythonOwner = -1;
    private String problem = "";

    PythonIndentationStructure(LanguageId language) {
        this.language = language; python.push(0L); pythonAlternate.push(0);
    }
    private PythonIndentationStructure(PythonIndentationStructure source) {
        language = source.language; python.addAll(source.python); pythonAlternate.addAll(source.pythonAlternate);
        pythonOpens = source.pythonOpens; certain = source.certain; region = source.region;
        pythonOwner = source.pythonOwner; problem = source.problem;
    }
    @Override public IndentationStructure copy() { return new PythonIndentationStructure(this); }
    @Override public Analysis analyze(String code, long indent, int alternate, int row, boolean continued) {
        String content = code.strip();
        var relation = content.isEmpty() ? relation(IndentationRole.COMMENT, python.size() - 1, -1, 0)
            : python(content, indent, alternate, row, continued);
        return new Analysis(code, relation, relation.depth());
    }
    @Override public int scopeDepth() { return 0; }
    @Override public java.util.Set<Integer> activeOwners() { return java.util.Set.of(); }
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

    private IndentationRelation relation(IndentationRole role, int depth, int owner, long offset) {
        return new IndentationRelation(role, region, depth, owner, -1, -1, offset, certain);
    }
    private void uncertain(String reason, int row) {
        certain = false;
        if (problem.isEmpty()) problem = reason + " on line " + (row + 1);
    }
    @Override public void finish() throws IOException {
        if (!problem.isEmpty()) throw new IOException(problem);
        if (language == LanguageId.PYTHON && pythonOpens) throw new IOException("Python block body is missing after line " + (pythonOwner + 1));
    }
}
