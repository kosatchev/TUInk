package dev.tuink.core;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.editor.format.*;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class IndentationSafetyRegressionTest {
    @org.junit.jupiter.api.io.TempDir java.nio.file.Path directory;
    private static final List<DocumentFormatSpec> MODES = List.of(
        new DocumentFormatSpec(null, LineEndingPolicy.KEEP, IndentationPolicy.SPACES, 2, 4),
        new DocumentFormatSpec(null, LineEndingPolicy.KEEP, IndentationPolicy.SPACES, 4, 2),
        new DocumentFormatSpec(null, LineEndingPolicy.KEEP, IndentationPolicy.TABS),
        new DocumentFormatSpec(null, LineEndingPolicy.KEEP, IndentationPolicy.SPACES),
        new DocumentFormatSpec(null, LineEndingPolicy.KEEP, IndentationPolicy.TABS, 2, 8),
        DocumentFormatSpec.autoIndentation());

    @Test void nestedHeredocScopesPreserveBashOutputAndBothLiteralBodies() throws Exception {
        for (String kind : List.of("command", "backtick", "process"))
        for (String outer : List.of("OUT", "'OUT'"))
        for (String inner : List.of("IN", "'IN'", "I\"N\"", "\\IN"))
        for (boolean stripTabs : List.of(false, true)) {
            String redirect = stripTabs ? "<<-" : "<<", tabs = stripTabs ? "\t" : "";
            String opening = switch (kind) {
                case "command" -> "printf '%s\\n' " + redirect + outer + " \"$(cat " + redirect + inner;
                case "backtick" -> "printf '%s\\n' " + redirect + outer + " \"`cat " + redirect + inner;
                default -> "cat " + redirect + outer + " <(cat " + redirect + inner;
            };
            String closing = kind.equals("command") ? ")\"" : kind.equals("backtick") ? "`\"" : ")";
            var source = List.of("f() {", "  local marker=first", "  marker=second", "  " + opening,
                tabs + "OUT", tabs + "  echo literal", tabs + "IN", closing,
                tabs + "    outer", tabs + "IN", tabs + "OUT", "}", "f");
            String expected = execute("/bin/bash", source);
            assertEquals("OUT\n  echo literal\n", expected);
            for (var mode : MODES) {
                var result = IndentationActionsTest.apply("f.sh", source, mode);
                assertEquals(expected, execute("/bin/bash", result), kind + " · " + outer + " · " + inner + " · " + stripTabs + " · " + mode);
                assertEquals(source.subList(4, 7), result.subList(4, 7));
                assertEquals(source.subList(8, 11), result.subList(8, 11));
            }
        }
    }

    @Test void sqlNationalAlternativeQuotesCannotExposeStringDataAsCode() {
        for (String prefix : List.of("q", "Q", "nq", "NQ", "nQ", "Nq")) {
            var source = List.of("SELECT " + prefix + "'[first'", "  literal", "  'last]' FROM dual;");
            for (var mode : MODES)
                assertThrows(java.io.IOException.class, () -> IndentationActionsTest.apply("f.sql", source, mode), prefix);
        }
    }

    @Test void compoundHeredocDelimitersCannotExposeLiteralBodyText() throws Exception {
        var source = List.of("f() {", "  local marker=first", "  marker=second",
            "  cat <<${unset:-BEGIN END}", "${unset:-BEGIN", "     literal", "word}",
            "${unset:-BEGIN END}", "}", "f");
        assertEquals("BEGIN\n     literal\nword\n", execute("/bin/bash", source));
        for (var mode : MODES) {
            List<String> result;
            try { result = IndentationActionsTest.apply("f.sh", source, mode); }
            catch (java.io.IOException unsupported) { continue; }
            assertEquals(execute("/bin/bash", source), execute("/bin/bash", result), mode.toString());
        }
    }

    @Test void parameterValuesCannotCloseASubstitutionOrActAsStructuralBraces() throws Exception {
        var source = List.of("f() {", "  local marker=first unset=", "  marker=second",
            "  printf '%s\\n' <<OUT \"$(printf '%s' ${unset:-)}; cat <<IN",
            "OUT", "  \" quote", "OUT", "  literal", "IN", ")\"", "  \" quote", "IN", "OUT", "}", "f");
        String expected = execute("/bin/bash", source);
        assertEquals(")OUT\n  \" quote\nOUT\n  literal\n", expected);
        for (var mode : MODES) {
            var result = IndentationActionsTest.apply("f.sh", source, mode);
            assertEquals(expected, execute("/bin/bash", result), mode.toString());
            assertEquals(source.subList(4, 9), result.subList(4, 9));
            assertEquals(source.subList(10, 13), result.subList(10, 13));
        }
        var ordinary = List.of("f() {", "  printf '%s\\n' ${unset:-if}", "  printf '%s\\n' ${unset:-done}", "}", "f");
        for (var mode : MODES)
            assertEquals(execute("/bin/bash", ordinary), execute("/bin/bash", IndentationActionsTest.apply("f.sh", ordinary, mode)));
    }

    @Test void unsupportedCompoundShellSubstitutionGrammarsRefuseWithoutGuessingLiteralBoundaries() throws Exception {
        var compound = List.of("f() {", "  local marker=first", "  marker=second",
            "  printf '%s\\n' <<OUT \"$(case x in x) cat <<IN", "OUT", "  \" quote", "OUT", "  literal", "IN",
            ";; esac)\"", "  \" quote", "IN", "OUT", "}", "f");
        assertEquals("OUT\n  \" quote\nOUT\n  literal\n", execute("/bin/bash", compound));
        for (var mode : MODES)
            assertThrows(java.io.IOException.class, () -> IndentationActionsTest.apply("f.sh", compound, mode));
        for (String word : List.of("${x:-${y}}", "${x:-\"$y\"}", "${x:-$(printf value)}")) {
            var source = List.of("f() {", "  value=" + word, "  printf '%s' \"$value\"", "}", "f");
            execute("/bin/bash", source);
            for (var mode : MODES)
                assertThrows(java.io.IOException.class, () -> IndentationActionsTest.apply("f.sh", source, mode));
        }
    }

    @Test void unquotedBraceArgumentsDoNotBecomeShellBlockOwners() throws Exception {
        for (String name : List.of("f", "my-function", "namespace::f", "функция"))
        for (String declaration : List.of(name + "() {", "function " + name + " {", "function " + name + "() {")) {
            var source = List.of(declaration, "  printf '%s\\n' x{", "  printf '%s\\n' }", "}", name);
            assertEquals("x{\n}\n", execute("/bin/bash", source));
            for (var mode : MODES)
                assertEquals("x{\n}\n", execute("/bin/bash", IndentationActionsTest.apply("f.sh", source, mode)));
            var resized = resize("f.sh", source);
            assertEquals("    printf '%s\\n' x{", resized.get(1));
            assertEquals("    printf '%s\\n' }", resized.get(2));
        }
    }

    @Test void pythonFormFeedIndentationRefusesBeforeItCanChangeBlockOwnership() throws Exception {
        for (var source : List.of(
                List.of("def f():", "  \f  if True:", "    print('nested')", "  print('body')", "f()"),
                List.of("def f():", "  if True:", "    print('nested')", "    \f  print('body')", "f()"))) {
            assertEquals("nested\nbody\n", execute("/usr/bin/python3", source));
            for (var mode : MODES)
                assertThrows(java.io.IOException.class, () -> IndentationActionsTest.apply("f.py", source, mode));
        }
        var literal = List.of("def f():", "        value = '''first", "  \f literal", "last'''", "        return value", "print(repr(f()))");
        String expected = execute("/usr/bin/python3", literal);
        for (var mode : MODES)
            assertEquals(expected, execute("/usr/bin/python3", IndentationActionsTest.apply("f.py", literal, mode)));
    }

    @Test void theFinalValidatorRejectsAChangeFromWhitespaceToTokenJoining() throws Exception {
        var source = List.of("printf '%s\\n' foo\\", "  bar");
        var joined = List.of(source.getFirst(), "bar");
        assertNotEquals(execute("/bin/bash", source), execute("/bin/bash", joined));
        var module = dev.tuink.language.LanguageModules.forFileName("f.sh");
        var operation = dev.tuink.editor.storage.StorageOperation.untracked();
        var assessment = module.assessIndentation(dev.tuink.editor.document.ImmutableLineSources.fromStrings(source), operation);
        assessment.requireComplete();
        assertThrows(java.io.IOException.class, () -> assessment.validate(
            dev.tuink.editor.document.ImmutableLineSources.fromStrings(joined), operation));
        assertDoesNotThrow(() -> assessment.validate(
            dev.tuink.editor.document.ImmutableLineSources.fromStrings(List.of(source.getFirst(), "    bar")), operation));
    }

    @Test void refusedConversionsKeepTheLiveDocumentFormatRevisionAndUndoHistory() throws Exception {
        for (var sample : List.of(
                List.of("f.py", "def f():", "  \f  if True:", "    pass", "  pass"),
                List.of("f.sql", "SELECT nq'[first'", "  literal", "  'last]' FROM dual;"))) {
            var content = sample.subList(1, sample.size());
            var model = new TextModel(new SimpleLineBuffer()); model.replaceLines(content);
            var tab = new EditorDocument(model).attach(LogicalEditorTextLayout::new, new EditorClipboard());
            tab.state().setCurrentResource(dev.tuink.storage.jvm.JvmDocumentStorage.resource(directory.resolve(sample.getFirst())));
            var metadata = model.fileMetadata(); long revision = model.revision();
            for (var mode : MODES) {
                assertThrows(java.io.IOException.class, () -> tab.engine().prepareFormatChange(mode)
                    .perform(dev.tuink.editor.storage.StorageOperation.untracked()));
                assertEquals(content, model.snapshotLines()); assertEquals(metadata, model.fileMetadata());
                assertEquals(revision, model.revision()); assertFalse(tab.state().isDirty()); assertFalse(tab.engine().undo());
            }
        }
    }

    @Test void quotedHeredocWordsPreserveBashOutputInEveryIndentationMode() throws Exception {
        for (String word : List.of("\"E\\OF\"", "'E\\OF'", "E'\\'OF")) {
            var source = List.of("f() {", "  cat <<" + word, "EOF", "  literal", "E\\OF", "}", "f");
            String expected = execute("/bin/bash", source);
            assertEquals("EOF\n  literal\n", expected);
            for (var spec : List.of(new DocumentFormatSpec(null, LineEndingPolicy.KEEP, IndentationPolicy.SPACES, 2, 4),
                    new DocumentFormatSpec(null, LineEndingPolicy.KEEP, IndentationPolicy.TABS), DocumentFormatSpec.autoIndentation())) {
                var result = IndentationActionsTest.apply("f.sh", source, spec);
                assertEquals(expected, execute("/bin/bash", result), word + " · " + spec);
                assertEquals(source.subList(2, 5), result.subList(2, 5));
            }
        }
    }

    @Test void multilineShellSubstitutionsRefuseBeforeChangingLiteralData() throws Exception {
        var lines = List.of("f() {", "    local result", "    result=\"$(printf '%s' \"first",
            "  literal", "  last\")\"", "    printf '%s' \"$result\"", "}", "f");
        assertEquals("first\n  literal\n  last", execute("/bin/bash", lines));
        assertThrows(java.io.IOException.class, () -> resize("f.sh", lines));
        assertThrows(java.io.IOException.class, () -> IndentationActionsTest.apply("f.sh", lines,
            DocumentFormatSpec.autoIndentation()));
        var singleLine = List.of("f() {", "  result=\"$(printf '%s' \"literal\")\"", "}");
        assertEquals(List.of("f() {", "    result=\"$(printf '%s' \"literal\")\"", "}"), resize("f.sh", singleLine));
    }

    @Test void multilineControlConditionsKeepBracedBodiesAndContinuationAlignment() throws Exception {
        for(String keyword:List.of("if","while","synchronized")) {
            var lines=List.of("void f() {","    "+keyword+" (","        ready() /* ) is comment text */","        && nested(check())) {",
                "        work();","    }","}");
            assertEquals(lines,IndentationActionsTest.apply("f.java",lines,DocumentFormatSpec.autoIndentation()),keyword);
            assertEquals(List.of("void f() {","  "+keyword+" (","    ready() /* ) is comment text */","    && nested(check())) {",
                "    work();","  }","}"),IndentationActionsTest.apply("f.java",lines,
                new DocumentFormatSpec(null,LineEndingPolicy.KEEP,IndentationPolicy.SPACES,4,2)),keyword);
        }
        var separateBrace=List.of("void f() {","    if (ready()","        && nested(check()))","    {","        work();","    }","}");
        assertEquals(separateBrace,IndentationActionsTest.apply("f.c",separateBrace,DocumentFormatSpec.autoIndentation()));
        var loop=List.of("void f() {","    for (int i = 0;","        i < count(); ++i) {","        work();","    }","}");
        assertEquals(loop,IndentationActionsTest.apply("f.c",loop,DocumentFormatSpec.autoIndentation()));
        var branches=List.of("void f() {","    switch (","        value()) {","        case 1:","            work();","            break;","    }","}");
        assertEquals(branches,IndentationActionsTest.apply("f.c",branches,DocumentFormatSpec.autoIndentation()));
        assertThrows(java.io.IOException.class,()->IndentationActionsTest.apply("f.c",
            List.of("void f() {","    if (","        ready())","        work();","}"),DocumentFormatSpec.autoIndentation()));
    }
    static List<String> resize(String file, List<String> lines) throws Exception {
        return IndentationActionsTest.apply(file, lines, new DocumentFormatSpec(null, LineEndingPolicy.KEEP, IndentationPolicy.SPACES, 2, 4));
    }
    @Test void dockerInstructionContinuationsKeepShellStringAndHereDocumentData() throws Exception {
        assertEquals(List.of("FROM base", "    RUN printf '%s' \\", "  \"literal\" \\", "  end", "    RUN echo done"),
            resize("Dockerfile", List.of("FROM base", "  RUN printf '%s' \\", "  \"literal\" \\", "  end", "  RUN echo done")));
        assertEquals(List.of("# escape=`", "    RUN echo `", "  data", "    RUN done"),
            resize("Dockerfile", List.of("# escape=`", "  RUN echo `", "  data", "  RUN done")));
    }
    @Test void shellCasePatternsDoNotBecomeControlCommandsAndNestedSubshellFunctionsHaveBlocks() throws Exception {
        var lines = List.of("shopt -s extglob", "outer() (", "    inner() {", "        case \"$1\" in", "             if|then|case) echo do ;;",
            "             @(foo|bar)) echo then ;;", "            *) echo else ;;", "        esac", "    }", "    inner x", ")", "outer x");
        assertEquals(lines, IndentationActionsTest.apply("f.sh", lines, DocumentFormatSpec.autoIndentation()));
        assertEquals(execute("/bin/bash", lines), execute("/bin/bash", resize("f.sh", lines)));
    }
    @Test void ansiShellStringsAndRustMultilineStringsKeepLiteralPrefixes() throws Exception {
        assertEquals(List.of("f() {", "    value=$'first\\'", "  literal", "  last'", "}"),
            resize("f.sh", List.of("f() {", "  value=$'first\\'", "  literal", "  last'", "}")));
        assertEquals(List.of("fn f() {", "    let value = \"first", "  literal", "  last\";", "}"),
            resize("f.rs", List.of("fn f() {", "  let value = \"first", "  literal", "  last\";", "}")));
    }
    @Test void everyRustRawStringPrefixKeepsItsCompleteMultilineBody() throws Exception {
        for (String prefix : List.of("r", "br", "cr")) for (String hashes : List.of("", "#", "###")) {
            String interior = hashes.isEmpty() ? "first \\" : "first \" \\";
            String opening = "  let value = " + prefix + hashes + "\"" + interior;
            var lines = List.of("fn f() {", opening, "  literal", "  last\"" + hashes + ";", "  consume(value);", "}");
            assertEquals(List.of("fn f() {", "  " + opening, "  literal", "  last\"" + hashes + ";",
                "    consume(value);", "}"), resize("f.rs", lines), prefix + hashes);
        }
        var quotes = List.of("fn f() {", "  let value = cr#\"first \"", "  literal", "  \" last\"#;", "}");
        assertEquals(List.of("fn f() {", "    let value = cr#\"first \"", "  literal", "  \" last\"#;", "}"),
            resize("f.rs", quotes));
    }
    @Test void unknownLiteralDialectsAndUnbracedBodiesGiveAtomicRefusals() {
        for (var fixture : List.of(List.of("f.sql", "  SELECT q'[literal", "  data ]'"),
                List.of("f.sql", "  SELECT [literal", "  data]"), List.of("f.dart", "  final value = r'first", "  last';"),
                List.of("f.sh", "  value=${x:-${y}", "  data}"), List.of("f.c", "  char *x = \"unfinished", "  data")))
            assertThrows(java.io.IOException.class, () -> resize(fixture.getFirst(), fixture.subList(1, fixture.size())), fixture.toString());
        assertThrows(java.io.IOException.class, () -> IndentationActionsTest.apply("f.c",
            List.of("void f() {", "    if (ready)", "        call();", "}"), DocumentFormatSpec.autoIndentation()));
    }
    @Test void docstringsParticipateInPythonBlocksButTheirValuesAreUnchanged() throws Exception {
        var original = List.of("def f():", "  \"\"\"", " raw", "  \"\"\"", "  return f.__doc__", "def g():",
            "    a = 1", "    b = 2", "    c = 3", "    d = 4", "    e = 5", "    return a", "print(repr(f()))");
        var formatted = IndentationActionsTest.apply("f.py", original, DocumentFormatSpec.autoIndentation());
        assertEquals("    \"\"\"", formatted.get(1));
        assertEquals(" raw", formatted.get(2));
        assertEquals("  \"\"\"", formatted.get(3));
        assertEquals("    return f.__doc__", formatted.get(4));
        assertEquals(execute("/usr/bin/python3", original), execute("/usr/bin/python3", formatted));
    }
    @Test void aLongShellParenthesisLineIsHandledWithBoundedWork() {
        assertTimeout(java.time.Duration.ofSeconds(5), () -> resize("f.sh", List.of("  echo " + "() ".repeat(15_000))));
    }
    private static String execute(String executable, List<String> lines) throws Exception {
        var process = new ProcessBuilder(executable, "-c", String.join("\n", lines)).redirectErrorStream(true).start();
        try {
            assertTrue(process.waitFor(5, TimeUnit.SECONDS));
            String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
            assertEquals(0, process.exitValue(), output); return output;
        } finally { process.destroyForcibly(); }
    }
}
