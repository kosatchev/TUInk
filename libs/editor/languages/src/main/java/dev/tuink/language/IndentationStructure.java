package dev.tuink.language;

import dev.tuink.editor.language.IndentationRelation;
import dev.tuink.editor.language.LanguageId;
import java.io.IOException;
import java.util.Set;

/** Bounded block relationships over lexically masked code. Unknown syntax never invents a block. */
sealed interface IndentationStructure permits BraceIndentationStructure, PythonIndentationStructure, ShellIndentationStructure {
    record Analysis(String code, IndentationRelation relation, int continuationDepth) {}

    static IndentationStructure create(LanguageId language) {
        return switch (language) {
            case PYTHON, YAML -> new PythonIndentationStructure(language);
            case SHELL -> new ShellIndentationStructure();
            default -> new BraceIndentationStructure(language);
        };
    }
    IndentationStructure copy();
    Analysis analyze(String code, long indent, int alternate, int row, boolean continued) throws IOException;
    int scopeDepth();
    Set<Integer> activeOwners();
    default boolean blockParenthesis(int column) { return false; }
    void finish() throws IOException;
}
