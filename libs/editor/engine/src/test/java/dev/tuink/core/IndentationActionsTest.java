package dev.tuink.core;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.format.*;
import dev.tuink.editor.storage.StorageOperation;
import java.util.List;
import org.junit.jupiter.api.Test;

class IndentationActionsTest {
    static List<String> apply(String file, List<String> lines, DocumentFormatSpec spec) throws Exception {
        return List.copyOf(ImmutableLineSources.strings(IndentationConversion.convert(ImmutableLineSources.fromStrings(lines),
            spec, 4, file, dev.tuink.editor.storage.DocumentFileMetadata.newDocument(lines.size()), StorageOperation.untracked()).source()));
    }
    static DocumentFormatSpec columns(IndentationPolicy policy) {
        return new DocumentFormatSpec(null, LineEndingPolicy.KEEP, policy, 0, 0, IndentationAction.KEEP_COLUMNS, 4);
    }
    @Test void preservingColumnsDoesNotRequireAnInferredStep() throws Exception {
        assertEquals(List.of("\t\t value"), apply("notes.txt", List.of("         value"), columns(IndentationPolicy.TABS)));
        assertThrows(java.io.IOException.class, () -> apply("notes.txt", List.of("         value"),
            new DocumentFormatSpec(null, LineEndingPolicy.KEEP, IndentationPolicy.SPACES, 3, 2)));
    }
    @Test void autoSourceStepCorrectsAnUnprovedShellCaseOffset() throws Exception {
        var lines = List.of("f() {", "    local x", "    case \"$x\" in", "         one) echo one ;;", "        *) echo other ;;", "    esac", "}");
        assertEquals(List.of("f() {", "  local x", "  case \"$x\" in", "    one) echo one ;;", "    *) echo other ;;", "  esac", "}"),
            apply("f.sh", lines, new DocumentFormatSpec(null, LineEndingPolicy.KEEP, IndentationPolicy.SPACES, 0, 2)));
    }
    @Test void continuationFollowsTheActualTokenAcrossAnInternalTabStop() throws Exception {
        var lines = List.of("void f() {", "    call(\tfirst,", "            second);", "}");
        assertEquals(List.of("void f() {", "  call(\tfirst,", "        second);", "}"), apply("f.c", lines,
            new DocumentFormatSpec(null, LineEndingPolicy.KEEP, IndentationPolicy.SPACES, 4, 2)));
    }
    @Test void autoformatNormalizesUnprovedOffsetsButRetainsLiteralBytes() throws Exception {
        var lines = List.of("f() {", "    local x", "    case \"$x\" in", "         one) echo one ;;", "        *) echo other ;;", "    esac",
            "       echo misplaced", "    cat <<'EOF'", "   literal", "EOF", "}");
        var formatted = apply("f.sh", lines, DocumentFormatSpec.autoIndentation());
        assertEquals("        one) echo one ;;", formatted.get(3));
        assertEquals("    echo misplaced", formatted.get(6));
        assertEquals("   literal", formatted.get(8));
        assertEquals(formatted, apply("f.sh", formatted, DocumentFormatSpec.autoIndentation()));
    }
    @Test void semanticDedentsAndUnsupportedContextsRefuseBeforePublication() {
        assertThrows(java.io.IOException.class, () -> apply("f.py", List.of("if True:", "    pass", "   pass"), DocumentFormatSpec.autoIndentation()));
        for (String file : List.of("Makefile", "data.yaml", "note.md", "page.html", "main.scala", "data.tsv"))
            assertThrows(java.io.IOException.class, () -> apply(file, List.of("    text"), DocumentFormatSpec.autoIndentation()), file);
        assertThrows(java.io.IOException.class, () -> apply("f.c", List.of("void f() {", "    call();"), DocumentFormatSpec.autoIndentation()));
    }
    @Test void nestedBlocksFollowTheirAlignedOpenerInsteadOfTheOuterCall() throws Exception {
        var lines = List.of("void f() {", "    before();", "    invoke(", "        [] {", "            work();", "        });", "    after();", "}");
        var resized = apply("f.cpp", lines, new DocumentFormatSpec(null, LineEndingPolicy.KEEP, IndentationPolicy.SPACES, 0, 2));
        assertEquals(List.of("void f() {", "  before();", "  invoke(", "    [] {", "      work();", "    });", "  after();", "}"), resized);
        var crooked = new java.util.ArrayList<>(lines);
        crooked.set(4, "           work();");
        assertEquals(lines, apply("f.cpp", crooked, DocumentFormatSpec.autoIndentation()));
        assertEquals(lines, apply("f.cpp", lines, DocumentFormatSpec.autoIndentation()));
    }
    @Test void multipleBlockOpenersOnOneLineKeepTheirRelativeDepth() throws Exception {
        assertEquals(List.of("class Main { void f() {", "    work();", "}}"), apply("Main.java",
            List.of("class Main { void f() {", "        work();", "}}"),
            new DocumentFormatSpec(null, LineEndingPolicy.KEEP, IndentationPolicy.SPACES, 4, 2)));
    }
    @Test void operatorContinuationsKeepTheirHangingOffset() throws Exception {
        var lines = List.of("void f() {", "    before();", "    int result =", "        first +", "        second;", "    after();", "}");
        assertEquals(List.of("void f() {", "  before();", "  int result =", "    first +", "    second;", "  after();", "}"),
            apply("f.c", lines, new DocumentFormatSpec(null, LineEndingPolicy.KEEP, IndentationPolicy.SPACES, 0, 2)));
        assertEquals(lines, apply("f.c", lines, DocumentFormatSpec.autoIndentation()));
    }
    @Test void blockCommentsAreDataAndAnUnprovedUnicodeTabAnchorIsDiagnosed() throws Exception {
        assertEquals(List.of("void f() {", "  /*", "       diagram", "    */", "}"), apply("f.c",
            List.of("void f() {", "    /*", "       diagram", "    */", "}"),
            new DocumentFormatSpec(null, LineEndingPolicy.KEEP, IndentationPolicy.SPACES, 4, 2)));
        var problem = assertThrows(java.io.IOException.class, () -> apply("f.c", List.of("void f() {", "    名前(\tfirst,", "             second);", "}"),
            new DocumentFormatSpec(null, LineEndingPolicy.KEEP, IndentationPolicy.SPACES, 4, 2)));
        assertTrue(problem.getMessage().contains("line 2"));
    }

    @Test void markdownStructuralTabsStayFourColumnsWithTwoColumnDisplay() throws Exception {
        var spec = new DocumentFormatSpec(null, LineEndingPolicy.KEEP, IndentationPolicy.SPACES, 0, 0, IndentationAction.KEEP_COLUMNS, 2);
        assertEquals(List.of("- root", "    - child", "      continued"), apply("note.md",
            List.of("- root", "\t- child", "\t  continued"), spec));
        assertEquals(List.of("\t- literal code"), apply("note.md", List.of("\t- literal code"), spec));
    }

    @Test void yamlLiteralTabsAreCopiedAfterTheContainerPrefix() throws Exception {
        assertEquals(List.of("root:", "    text: |", "      \tliteral"), apply("f.yaml",
            List.of("root:", "  text: |", "    \tliteral"),
            new DocumentFormatSpec(null, LineEndingPolicy.KEEP, IndentationPolicy.SPACES, 2, 4)));
    }

    @Test void pythonSemanticTabsAndDisplayAlignmentAreIndependent() throws Exception {
        var lines = List.of("if True:", "\tcall(first,", "              second)", "\tpass");
        assertEquals(List.of("if True:", "        call(first,", "                  second)", "        pass"),
            apply("f.py", lines, columns(IndentationPolicy.SPACES)));
        assertThrows(java.io.IOException.class, () -> apply("f.py", List.of("if True:", "    pass"), columns(IndentationPolicy.TABS)));
    }
}
