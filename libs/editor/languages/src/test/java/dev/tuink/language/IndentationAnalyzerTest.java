package dev.tuink.language;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.editor.language.*;
import dev.tuink.editor.storage.StorageOperation;
import java.util.List;
import org.junit.jupiter.api.Test;

class IndentationAnalyzerTest {
    static IndentationSummary analyze(String file, List<String> lines) throws Exception {
        return IndentationAnalyzer.sample(LanguageModules.detect(file, lines.getFirst()), lines.size(), lines::get, 4, StorageOperation.untracked());
    }
    @Test void shellCaseAlignmentAndHeredocDataDoNotChangeTheFourColumnStep() throws Exception {
        var result = analyze("ai.sh", List.of("#!/bin/bash", "help_text() {", "    cat <<'HELP'", "       literal", "HELP", "}",
            "sudo_policy() {", "    local output", "    case \"$output\" in", "         *\"allowed\"*) echo allowed ;;",
            "         *\"denied\"*) echo denied ;;", "        *) echo unknown ;;", "    esac", "}"));
        assertEquals(4, result.confidentStep());
        assertEquals(IndentationRole.OFFSET, result.line(9).indent().relation().role());
        assertEquals(IndentationRole.DATA, result.line(3).indent().relation().role());
        assertEquals(IndentationSummary.Style.SPACES, result.style());
    }
    @Test void tabIndentationWithSpaceAlignmentIsNotMixed() throws Exception {
        var result = analyze("f.java", List.of("class C {", "\tvoid f() {", "\t\tcall(", "                argument);", "\t}", "}"));
        assertEquals(IndentationSummary.Style.TABS, result.style());
        assertEquals(4, result.confidentStep());
    }
    @Test void unrelatedFunctionsCanHaveDifferentStructuralSteps() throws Exception {
        var result = analyze("f.py", List.of("def a():", "  pass", "", "def b():", "    pass"));
        assertTrue(result.mixedSteps());
        assertEquals(java.util.Set.of(2, 4), new java.util.HashSet<>(result.regionSteps().values()));
    }
    @Test void arbitraryStepsAreEstablishedByBlocksAndNumericRemaindersAreNotProof() throws Exception {
        for (int step : List.of(1, 3, 6, 8)) {
            var result = analyze("f.py", List.of("def f():", " ".repeat(step) + "if True:", " ".repeat(step * 2) + "pass"));
            assertEquals(step, result.confidentStep());
        }
        assertEquals(0, analyze("notes.txt", List.of("       first", "         second")).confidentStep());
    }
    @Test void shellRegexParenthesesDoNotTurnFollowingFunctionsIntoContinuations() throws Exception {
        var result = analyze("f.sh", List.of("test_path() {", "    [[ \"$1\" =~ ^[[:space:]]*(#.*)?$ ]]", "}",
            "next() (", "    if true; then", "        echo ok", "    fi", ")"));
        assertEquals(4, result.confidentStep());
        assertEquals(IndentationRole.BLOCK, result.line(5).indent().relation().role());
        assertEquals(2, result.line(5).indent().relation().depth());
    }
    @Test void analysisIsBoundedAndCancellationRemainsObservable() throws Exception {
        var lines = java.util.Collections.nCopies(300, "    value");
        assertTrue(analyze("f.py", lines).limited());
        var operation = StorageOperation.untracked(); operation.requestCancellation();
        assertThrows(java.io.InterruptedIOException.class, () -> IndentationAnalyzer.sample(LanguageModules.forFileName("f.py"),
            lines.size(), lines::get, 4, operation));
    }
}
