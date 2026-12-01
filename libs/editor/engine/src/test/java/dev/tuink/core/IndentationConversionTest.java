package dev.tuink.core;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.format.*;
import dev.tuink.editor.storage.StorageOperation;
import java.util.List;
import org.junit.jupiter.api.Test;

class IndentationConversionTest {
    static List<String> convert(String file, List<String> lines, int from, int to) throws Exception {
        var source = ImmutableLineSources.fromStrings(lines);
        var spec = new DocumentFormatSpec(null, LineEndingPolicy.KEEP, IndentationPolicy.SPACES, from, to);
        return List.copyOf(ImmutableLineSources.strings(IndentationConversion.convert(source, spec, 4, file,
            dev.tuink.editor.storage.DocumentFileMetadata.newDocument(lines.size()), StorageOperation.untracked()).source()));
    }

    @Test void pythonPreservesLiteralDataAndTranslatesContinuedArguments() throws Exception {
        assertEquals(List.of("def f():", "    call(", "         argument)", "    text = \"\"\"", "  literal", "  \"\"\""),
            convert("f.py", List.of("def f():", "  call(", "       argument)", "  text = \"\"\"", "  literal", "  \"\"\""), 2, 4));
    }

    @Test void explicitCodeConversionKeepsTrailingWhitespaceAndSupportsUnusualSteps() throws Exception {
        assertEquals(List.of("void f() {", "        child();  ", "        if (ready) {", "                leaf();", "        }", "}"),
            convert("f.c", List.of("void f() {", "   child();  ", "   if (ready) {", "      leaf();", "   }", "}"), 3, 8));
    }

    @Test void keepExistingAcceptsAnUnfinishedScript() throws Exception {
        var source = ImmutableLineSources.fromStrings(List.of("f() {", "  cat <<EOF", "    data"));
        assertSame(source, IndentationConversion.convert(source,
            new DocumentFormatSpec(null, LineEndingPolicy.KEEP), 4, "f.sh", dev.tuink.editor.storage.DocumentFileMetadata.newDocument(source.lineCount()), StorageOperation.untracked()).source());
    }

    @Test void shellConvertsCodeAndPreservesBothHeredocBodiesExactly() throws Exception {
        var lines = List.of("f() {", "  n=$((1 << 3))", "  cat <<'EOF' <<-SECOND", "  { literal", "EOF",
            "\t other", "\tSECOND", "  echo done", "}");
        assertEquals(List.of("f() {", "    n=$((1 << 3))", "    cat <<'EOF' <<-SECOND", "  { literal", "EOF",
            "\t other", "\tSECOND", "    echo done", "}"), convert("f.sh", lines, 2, 4));
    }

    @Test void markdownMovesListContentTogetherAndPreservesFencedAndIndentedCode() throws Exception {
        assertEquals(List.of("- root", "    - child", "      continued", "      ```python", "        value", "      ```", "paragraph", "", "    literal"),
            convert("note.md", List.of("- root", "  - child", "    continued", "    ```python", "      value", "    ```", "paragraph", "", "    literal"), 2, 4));
    }

    @Test void formatsWithStructuralTabsRejectIndentationChanges() {
        for (String name : List.of("Makefile", "data.tsv", "data.csv", "change.patch", "old.for")) {
            assertThrows(java.io.IOException.class, () -> convert(name, List.of("\tvalue"), 4, 2), name);
        }
        assertThrows(java.io.IOException.class, () -> convert("data.tsv", List.of("#!/bin/bash", "\tvalue"), 4, 2));
    }

    @Test void extensionlessScriptUsesItsShebang() throws Exception {
        assertEquals(List.of("#!/bin/bash", "f() {", "    cat <<EOF", "  literal", "EOF", "}"),
            convert("run", List.of("#!/bin/bash", "f() {", "  cat <<EOF", "  literal", "EOF", "}"), 2, 4));
    }

    @Test void pythonRejectsAnExplicitStepThatSplitsEquivalentTabAndSpaceLevels() throws Exception {
        var lines = List.of("if True:", "        print(1)", "\tprint(2)");
        assertThrows(java.io.IOException.class, () -> convert("f.py", lines, 4, 2));
        assertThrows(java.io.IOException.class, () -> convert("f.py", lines, 8, 2));
    }

    @Test void quotedSubstitutionHeredocAndUnfinishedHeredocAreSafe() throws Exception {
        assertEquals(List.of("f() {", "    value=\"$(cat <<'EOF'", "  data ) \"", "EOF", "  )\"", "}"),
            convert("f.sh", List.of("f() {", "  value=\"$(cat <<'EOF'", "  data ) \"", "EOF", "  )\"", "}"), 2, 4));
        assertThrows(java.io.IOException.class, () -> convert("f.sh", List.of("  cat <<EOF", "  data"), 2, 4));
    }

    @Test void multilineLiteralsKeepTheirBytesAcrossLanguageFamilies() throws Exception {
        for (var example : List.of(
            List.of("f.js", "function f() {", "  let value = `", "  raw ${x}", "  `;", "}"),
            List.of("f.cpp", "void f() {", "  auto value = R\"end(", "  raw )", "  )end\";", "}"),
            List.of("f.sql", "BEGIN", "  SELECT $tag$", "  raw { )", "  $tag$;", "END;"))) {
            assertEquals(List.of(example.get(1), "    " + example.get(2).stripLeading(), example.get(3), example.get(4), example.get(5)),
                convert(example.get(0), example.subList(1, 6), 2, 4), example.get(0));
        }
    }

    @Test void outerFormatsPreserveEmbeddedData() throws Exception {
        assertEquals(List.of("FROM base", "    RUN <<EOF", "  literal", "EOF", "    RUN echo done"),
            convert("Dockerfile", List.of("FROM base", "  RUN <<EOF", "  literal", "EOF", "  RUN echo done"), 2, 4));
        assertThrows(java.io.IOException.class, () -> convert("f.html",
            List.of("<div>", "  <script>", "  let data = `", "    literal", "  `;", "  </script>", "  text", "</div>"), 2, 4));
    }

    @Test void markdownRejectsAStepThatWouldDetachAChildList() {
        assertThrows(java.io.IOException.class, () -> convert("f.md", List.of("- root", "  - child"), 2, 1));
        assertThrows(java.io.IOException.class, () -> convert("f.md", List.of("  - root"), 2, 4));
    }

    @Test void bashAndPythonKeepTheirObservableOutputAfterConversion() throws Exception {
        for (var example : List.of(
            List.of("/bin/bash", "f.sh", "f() {", "  n=$((1 << 3))", "  cat <<'EOF'", "  raw ) {", "EOF", "  printf '%s\\n' \"$n\"", "}", "f"),
            List.of("/usr/bin/python3", "f.py", "def f():", "  raw = \"\"\"", "  literal", "  \"\"\"", "  return (raw, 2 + 3)", "print(repr(f()))"))) {
            if (!java.nio.file.Files.isExecutable(java.nio.file.Path.of(example.get(0)))) continue;
            var original = example.subList(2, example.size());
            var converted = convert(example.get(1), original, 2, 4);
            assertEquals(execute(example.get(0), original), execute(example.get(0), converted), example.get(1));
        }
    }

    private static String execute(String interpreter, List<String> lines) throws Exception {
        var process = new ProcessBuilder(interpreter, "-c", String.join("\n", lines)).redirectErrorStream(true).start();
        try {
            assertTrue(process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS));
            String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertEquals(0, process.exitValue(), output);
            return output;
        } finally { process.destroyForcibly(); }
    }
}
