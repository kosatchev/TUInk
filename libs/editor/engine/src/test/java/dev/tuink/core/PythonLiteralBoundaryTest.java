package dev.tuink.core;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import dev.tuink.editor.format.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PythonLiteralBoundaryTest {
    @TempDir Path directory;
    @Test void replacementFieldsOwnTheirNestedQuotesAndFormats() throws Exception {
        pythonAvailable(true);
        var cases = new ArrayList<String>();
        for (String outer : List.of("'''", "\"\"\"")) for (String inner : List.of("'''", "\"\"\""))
        for (String prefix : List.of("", "r", "f")) cases.add("def f():\n  value = f" + outer + "first {(" + prefix + inner
            + "inside\n  literal\n  last" + inner + ")}\n  outer literal\n  final" + outer + "\n  return value\nprint(f())");
        cases.add("def f():\n  value = f\"\"\"{3!r:>{2}} {{literal}}\n  text\n  end\"\"\"\n  return value");
        cases.add("def f():\n  value = rf\"\"\"\\{('same')}\n  text\n  end\"\"\"\n  return value");
        cases.add("def f():\n  value = f\"\"\"\\N{LEFT CURLY BRACKET} {1}\n  text\n  end\"\"\"\n  return value");
        cases.add("def f():\n  value = f\"{(\n  'text' # } and quotes are a comment\n  )}\"\n  return value");
        int variant = 1000;
        for (String text : cases) {
            String expected = syntax(text, variant++);
            for (int target : List.of(4, 8)) {
                var result = IndentationActionsTest.apply("f.py", List.of(text.split("\n", -1)),
                    new DocumentFormatSpec(null, LineEndingPolicy.KEEP, IndentationPolicy.SPACES, 2, target));
                assertEquals(expected, syntax(String.join("\n", result), variant++), text);
            }
        }
        String original = cases.getFirst();
        assertNotEquals(syntax(original,variant++),syntax(original.replace("\n  literal\n", "\n    literal\n"),variant),
            "The independent oracle must detect a changed nested literal value");
    }
    @Test void protectedLiteralPrefixesDoNotHideClosingSyntax() throws Exception {
        pythonAvailable(false);
        int variant = 0;
        for (String quote : List.of("'''", "\"\"\"")) for (String prefix : List.of("", "r", "f"))
        for (String wrapper : List.of("paren", "list", "call", "none")) for (boolean inline : List.of(false, true)) {
            String opening = switch (wrapper) { case "paren" -> "("; case "list" -> "["; case "call" -> "str("; default -> ""; };
            String closing = switch (wrapper) { case "paren", "call" -> ")"; case "list" -> "]"; default -> ""; };
            String text = "def f():\n  a = " + opening + prefix + quote + "first\n  literal\n  last" + quote
                + (inline ? closing : "\n  " + closing) + "\n  return a\nprint(repr(f()))";
            var source = List.of(text.split("\n", -1)); String expected = syntax(text, variant++);
            for (var spec : List.of(DocumentFormatSpec.autoIndentation(),
                new DocumentFormatSpec(null, LineEndingPolicy.KEEP, IndentationPolicy.SPACES, 2, 4))) {
                var result = IndentationActionsTest.apply("f.py", source, spec);
                assertEquals(expected, syntax(String.join("\n", result), variant++), prefix + quote + " · " + wrapper + " · " + inline);
            }
        }
    }
    private static void pythonAvailable(boolean modern) throws Exception {
        boolean available = Files.isExecutable(Path.of("/usr/bin/python3"));
        if (Boolean.getBoolean("tuink.requirePythonOracle")) assertTrue(available,"The semantic corpus requires /usr/bin/python3");
        assumeTrue(available);
        if (modern) {
            var version = new ProcessBuilder("/usr/bin/python3", "-c", "import sys; sys.exit(0 if sys.version_info >= (3,12) else 77)").start();
            assertTrue(version.waitFor(5,TimeUnit.SECONDS));
            if (Boolean.getBoolean("tuink.requirePythonOracle")) assertEquals(0,version.exitValue(),"The semantic corpus requires Python 3.12 or newer");
            assumeTrue(version.exitValue() == 0);
        }
    }
    private String syntax(String text, int variant) throws Exception {
        Path file = directory.resolve("variant-" + variant + ".py"); Files.writeString(file, text);
        // Parse known fixtures without executing document code; compare structure and literal values independently.
        var process = new ProcessBuilder("/usr/bin/python3", "-c",
            "import ast,pathlib,sys; print(ast.dump(ast.parse(pathlib.Path(sys.argv[1]).read_text()),include_attributes=False))", file.toString())
            .redirectErrorStream(true).start();
        try {
            assertTrue(process.waitFor(5, TimeUnit.SECONDS));
            String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertEquals(0, process.exitValue(), output); return output;
        } finally { process.destroyForcibly(); }
    }
}
