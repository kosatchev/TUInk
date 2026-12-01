package dev.tuink.core;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.editor.format.*;
import java.util.List;
import org.junit.jupiter.api.Test;

class IndentationPeerAlignmentTest {
    private static List<String> format(String file, List<String> lines) throws Exception {
        return IndentationActionsTest.apply(file, lines, DocumentFormatSpec.autoIndentation());
    }
    private static List<String> resize(String file, List<String> lines) throws Exception {
        return IndentationActionsTest.apply(file, lines, new DocumentFormatSpec(null, LineEndingPolicy.KEEP, IndentationPolicy.SPACES, 4, 2));
    }
    @Test void raggedShellBranchesAreNotInventedAlignments() throws Exception {
        var original = List.of("load_config() {", "\tlocal key", "\twhile read key; do", "\t\tcase \"$key\" in",
            "\t\t\tAGENT_USER) AGENT=$value ;;", "\t\t\tWORKSPACE) WORKSPACE=$value ;;", "\t DESKTOP_WIDTH) WIDTH=$value ;;",
            "\t\t\tHEIGHT) HEIGHT=$value ;;", "\t SOCKET_DIR) DIR=$value ;;", "   WESTON_UNIT) UNIT=$value ;;",
            "\t\t\t*) fail unknown ;;", "\t\tesac", "\tdone", "}");
        var formatted = format("ai.sh", original);
        for (int row : List.of(4, 5, 6, 7, 8, 9, 10)) assertTrue(formatted.get(row).startsWith("\t\t\t"), formatted.get(row));
        assertEquals(formatted, format("ai.sh", formatted));
        var resized = resize("ai.sh", original);
        for (int row : List.of(4, 5, 6, 7, 8, 9, 10)) assertEquals(6, resized.get(row).length() - resized.get(row).stripLeading().length(), resized.get(row));
    }
    @Test void lonePositiveOffsetIsFixedButRepeatedPaddingIsPreserved() throws Exception {
        var original = List.of("f() {", "    local x", "    case $x in", "         one) echo one ;;", "         two) echo two ;;",
            "                         three) echo three ;;", "        *) echo fallback ;;", "    esac", "}");
        var formatted = format("f.sh", original);
        assertEquals(original.get(3), formatted.get(3)); assertEquals(original.get(4), formatted.get(4));
        assertEquals("        three) echo three ;;", formatted.get(5));
        assertEquals("     one) echo one ;;", resize("f.sh", original).get(3));
    }
    @Test void assignmentsUseTokenEvidenceAcrossBraceLanguages() throws Exception {
        for (String file : List.of("f.c", "f.cpp", "F.java", "f.cs", "f.js", "f.ts", "f.go", "f.rs", "f.kt", "f.groovy", "f.dart")) {
            var aligned = List.of("void f() {", "    before();", "    int longest = 1;", "       int tiny = 2;", "    after();", "}");
            assertEquals(aligned, format(file, aligned), file);
            assertEquals("     int tiny = 2;", resize(file, aligned).get(3), file);
            var crooked = List.of("void f() {", "    before();", "    int longest = 1;", "                       int tiny = 2;", "    after();", "}");
            assertEquals("    int tiny = 2;", format(file, crooked).get(3), file);
            assertEquals("  int tiny = 2;", resize(file, crooked).get(3), file);
        }
    }
    @Test void propertyAndArrayTablesPreserveProvedColumns() throws Exception {
        var object = List.of("{", "    \"longest\": 1,", "      \"short\": 2", "}");
        assertEquals(object, format("data.json", object));
        assertEquals(List.of("{", "  \"longest\": 1,", "    \"short\": 2", "}"), resize("data.json", object));
        var array = List.of("[", "    100,", "      2,", "    300", "]");
        assertEquals(array, format("data.json", array));
    }
    @Test void continuationsAndClosersRejectIndividualOutliers() throws Exception {
        var original = List.of("void f() {", "    before();", "    call(first,", "         second,", "                             third,", "         fourth);", "    after();", "}");
        var fixed = format("f.c", original);
        assertEquals("         third,", fixed.get(4));
        assertEquals("       third,", resize("f.c", original).get(4));
        var hanging = List.of("void f() {", "    before();", "    call(", "        first,", "  second,", "        third", "                );", "    after();", "}");
        var changed = resize("f.c", hanging);
        assertEquals("    second,", changed.get(4)); assertEquals("  );", changed.get(6));
    }
    @Test void ordinarySwitchLabelsAndBodiesHaveSeparateStructuralDepths() throws Exception {
        var original = List.of("void f() {", "    switch (x) {", "        case 1:", "            run();", " case 2:",
            "           run();", "        default:", "             run();", "    }", "}");
        var fixed = format("f.cpp", original);
        assertEquals("        case 2:", fixed.get(4));
        for (int row : List.of(3, 5, 7)) assertEquals("            run();", fixed.get(row));
        assertEquals("    case 2:", resize("f.cpp", original).get(4));
    }
    @Test void consistentOutdentedLabelsRemainAStyleButIsolatedOutdentsDoNot() throws Exception {
        var original = List.of("void f() {", "    switch (x) {", "    case 1:", "        run();", "    default:", "        run();", "    }", "}");
        assertEquals(original, format("f.c", original));
        assertEquals("  case 1:", resize("f.c", original).get(2));
    }
    @Test void semanticIndentationAndLiteralValuesRemainProtected() throws Exception {
        assertThrows(java.io.IOException.class, () -> format("f.py", List.of("if True:", "    pass", "   pass")));
        for (String file : List.of("Makefile", "data.tsv", "data.yaml", "note.md", "page.html"))
            assertThrows(java.io.IOException.class, () -> format(file, List.of("    literal")), file);
        var original = List.of("f() {", "    local x", "    cat <<'EOF'", "  ragged literal", "EOF", "}");
        assertEquals("  ragged literal", format("f.sh", original).get(3));
    }
    @Test void aPhysicalTokenJoinIsDataRatherThanAnUnderindentedArgument() throws Exception {
        var original = List.of("f() {", "    printf '%s\\n' foo\\", "bar", "}", "f");
        var changed = resize("f.sh", original);
        assertEquals("bar", changed.get(2));
        assertEquals(output(original), output(changed));
        var allman = List.of("void f()", "{", "    switch (x)", "    {", "        case 1:", "            run();", "        default:", "            run();", "    }", "}");
        assertEquals(allman, format("f.c", allman));
    }
    @Test void propertyValuesAndArrowArmsHaveContinuationLevelsWithoutBeingCaseLabels() throws Exception {
        for (String file : List.of("f.js", "f.ts")) {
            var original = List.of("const object = {", "    default:", "        value,", "    other: 2", "};");
            assertEquals(original, format(file, original));
            assertEquals("    value,", resize(file, original).get(2));
        }
        for (String file : List.of("f.css", "f.scss")) {
            var original = List.of(".test {", "    color:", "        red;", "    margin: 0;", "}");
            assertEquals(original, format(file, original));
            assertEquals("    red;", resize(file, original).get(2));
        }
        var object = List.of("{", "    \"value\":", "        {", "            \"nested\": 1", "        }", "}");
        assertEquals(object, format("data.json", object));
        assertEquals("      \"nested\": 1", resize("data.json", object).get(3));
        var arms = List.of("fn f() {", "    let v = match x {", "        A =>", "            one(),", "        B =>", "  two(),", "    };", "}");
        assertEquals("            two(),", format("f.rs", arms).get(5));
        assertEquals("      two(),", resize("f.rs", arms).get(5));
    }
    private static String output(List<String> lines) throws Exception {
        var process = new ProcessBuilder("/bin/bash", "-c", String.join("\n", lines)).redirectErrorStream(true).start();
        try {
            assertTrue(process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS));
            var output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertEquals(0, process.exitValue(), output); return output;
        } finally { process.destroyForcibly(); }
    }
}
