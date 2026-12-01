package dev.tuink.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.format.*;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** Runtime/compiler oracles and formatting fixed points exercise complete language consumers. */
class AutoformatStructureTest {
    @TempDir Path directory;
    private static final DocumentFormatSpec AUTO = DocumentFormatSpec.autoIndentation();
    private static final List<DocumentFormatSpec> MODES = List.of(AUTO,
        new DocumentFormatSpec(null, LineEndingPolicy.KEEP, IndentationPolicy.SPACES, 4, 2),
        new DocumentFormatSpec(null, LineEndingPolicy.KEEP, IndentationPolicy.TABS));

    @Test void shellWordsCannotBecomePartialKeywordsOrLoseTheirFunctionBody() throws Exception {
        var names = new ArrayList<>(List.of("for-each", "if+then", "case::fold", "while.loop", "done-tool", "функция",
            "for\u2003tool", "if\u3000tool"));
        for (String keyword : List.of("if", "for", "case", "then", "done", "esac", "select", "function"))
            for (String suffix : List.of("-tool", ".tool", "::tool", "+tool")) names.add(keyword + suffix);
        for (String name : names)
        for (String declaration : List.of(name + "() {", "function " + name + " {", name + "() (")) {
            var source = List.of(declaration, "    printf '%s\\n' ok", declaration.endsWith("(") ? ")" : "}", name);
            assertEquals("ok\n", bash(source), declaration);
            assertEquals(source, apply("f.sh", source, AUTO), declaration);
            for (var mode : MODES) assertEquals("ok\n", bash(apply("f.sh", source, mode)), declaration + " · " + mode);
        }
        for (String keyword : List.of("if", "for", "case", "while", "done")) {
            var source = List.of("function " + keyword + " {", "    printf '%s\\n' ok", "}", "'" + keyword + "'");
            assertEquals("ok\n", bash(source));
            assertEquals(source, apply("f.sh", source, AUTO));
        }
    }

    @Test void shellHeadersPrefixesAndContinuedArgumentsKeepTheirCommandScope() throws Exception {
        var source = List.of("TIMEFORMAT=''", "f() {", "    local if=first for=second",
            "    printf '%s\\n' \\", "        if \\", "        for \\", "        case",
            "    printf '%s\\n' \"first", "  literal", "last\" if",
            "    for word in if for case then do done", "    do", "        printf '%s\\n' \"$word\"", "    done",
            "    if [[ $if = first && ( $for = second ) ]]", "    then", "        printf '%s\\n' then", "    else",
            "        printf '%s\\n' else", "    fi", "    time -p if true; then", "        printf '%s\\n' timed", "    fi",
            "    coproc WORKER {", "        :", "    }", "    wait", "    printf '%s\\n' [[ x[[y ]]", "}", "f");
        String expected = bash(source);
        assertEquals(source, apply("f.sh", source, AUTO));
        for (var mode : MODES) assertEquals(expected, bash(apply("f.sh", source, mode)), mode.toString());
    }

    @Test void shellSubstitutionsCannotConsumeAnEnclosingSubshellOrInventBlocks() throws Exception {
        var source = List.of("f() (", "    value=$(printf '%s' if)", "    other=<(printf '%s' for)",
            "    printf '%s\\n' \"$value\"", "    case $value in", "        if|for) printf '%s\\n' first ;;&",
            "        *) printf '%s\\n' second ;&", "        ('esac') printf '%s\\n' third ;;", "    esac", ")", "f");
        String expected = bash(source);
        assertEquals(source, apply("f.sh", source, AUTO));
        for (var mode : MODES) assertEquals(expected, bash(apply("f.sh", source, mode)));
    }

    @Test void shellExpressionsAndArraysShareTheContinuationAndClosingLayout() throws Exception {
        var source = List.of("f() {", "    local values=(", "        if", "        for", "        case", "    )",
            "    printf '%s\\n' \"${values[@]}\"", "    for ((", "        i = 0;", "        i < 2;", "        ++i", "    )); do",
            "        printf '%s\\n' \"$i\"", "    done", "    if [[", "        $i = 2", "    ]]; then",
            "        printf '%s\\n' yes", "    fi", "}", "f");
        String expected = bash(source);
        assertEquals(source, apply("f.sh", source, AUTO));
        for (var mode : MODES) assertEquals(expected, bash(apply("f.sh", source, mode)));
    }

    @Test void casePatternsCannotActAsClosingOrBranchKeywords() throws Exception {
        for (String word : List.of("if", "then", "do", "else", "elif", "fi", "done")) {
            var source = List.of("f() {", "    case $1 in", "        " + word + ")", "            printf '%s\\n' match",
                "        ;;", "        *)", "            printf '%s\\n' fallback", "        ;;", "    esac", "}", "f " + word);
            assertEquals("match\n", bash(source));
            assertEquals(source, apply("f.sh", source, AUTO));
            for (var mode : MODES) assertEquals("match\n", bash(apply("f.sh", source, mode)));
        }
    }

    @Test void switchLabelsAndBracedArmsRetainCompiledJavaBehavior() throws Exception {
        for (String separator : List.of(" ", "\t", " /* label */ ")) {
            var source = List.of("public class Program {", "    public static void main(String[] args) {", "        int total = 0;",
                "        for (int value = 0; value < 3; value++) {", "            switch (value) {",
                "                case" + separator + "0: {", "                    total += 1;", "                    break;", "                }",
                "                case" + separator + "1:", "                    total += 2;", "                    break;",
                "                default : {", "                    total += 3;", "                }", "            }", "        }",
                "        System.out.print(total);", "    }", "}");
            assertEquals("6", java(source));
            assertEquals(source, apply("Program.java", source, AUTO));
            for (var mode : MODES) assertEquals("6", java(apply("Program.java", source, mode)));
        }
    }

    @Test void keywordShapedPropertiesMethodsAndSelectorsAreNotControlHeaders() throws Exception {
        for (String file : List.of("f.js", "f.ts")) {
            var source = List.of("const value = {", "    if: 1,", "    for: 2,", "    while: 3,", "    switch: 4,", "    catch: 5,",
                "    else: 6,", "    do: 7,", "    synchronized: 8,", "    if()", "    {", "        return 1;", "    }", "};");
            assertEquals(source, apply(file, source, AUTO));
        }
        var selectors = List.of("if-foo", "{", "    color: red;", "}", "while-active", "{", "    color: blue;", "}");
        for (String file : List.of("f.css", "f.scss")) assertEquals(selectors, apply(file, selectors, AUTO));
        var optional = List.of("interface Values {", "    if?: string;", "    else?: string;", "    do?: () => void;", "}");
        assertEquals(optional, apply("f.ts", optional, AUTO));
        var when = List.of("fun f(value: Int): Int {", "    return when (value) {", "        1 -> 2", "        else -> 3", "    }", "}");
        assertEquals(when, apply("f.kt", when, AUTO));
    }

    @Test void controlVocabularyBelongsToTheActualLanguage() throws Exception {
        for (var sample : List.of(
            new Sample("f.c", "void f() {\n    catch(\n        first,\n        second);\n}"),
            new Sample("f.kt", "fun f() {\n    synchronized(\n        first,\n        second)\n}"),
            new Sample("f.go", "func f() {\n    while(\n        first,\n        second)\n}"),
            new Sample("f.rs", "fn f() {\n    switch(\n        first,\n        second);\n}"))) {
            var source = List.of(sample.text().split("\n", -1));
            assertEquals(source, apply(sample.file(), source, AUTO), sample.file());
        }
        var select = List.of("func f(ch chan int) {", "    select {", "    case ch <- 1:", "        consume()",
            "    default:", "        fallback()", "    }", "}");
        assertEquals(select, apply("f.go", select, AUTO));
    }

    @Test void expressionsRetainTheirScopeAcrossPhysicalLinesAndNestedBlocks() throws Exception {
        for (String file : List.of("f.js", "f.ts")) {
            var source = List.of("function f() {", "    object.", "        if()", "    object.", "        else()", "}");
            assertEquals(source, apply(file, source, AUTO));
        }
        for (var sample : List.of(
            new Sample("f.go", "func f() {\n    if ready &&\n        check() {\n        consume()\n    }\n}"),
            new Sample("f.rs", "fn f() {\n    if ready &&\n        check() {\n        consume();\n    }\n}"),
            new Sample("f.cpp", "void f() {\n    invoke(\n        [] {\n            if (ready()) {\n                consume();\n            }\n        });\n}"))) {
            var source = List.of(sample.text().split("\n", -1));
            assertEquals(source, apply(sample.file(), source, AUTO), sample.file());
        }
    }

    @Test void arrowSwitchArmsKeepTheirExplicitBlockDepth() throws Exception {
        var source = List.of("public class Program {", "    public static void main(String[] args) {", "        int total = 0;",
            "        for (int value = 0; value < 3; value++) {", "            switch (value) {", "                case 0 -> {",
            "                    total += 1;", "                }", "                case 1 -> total += 2;", "                default -> {",
            "                    total += 3;", "                }", "            }", "        }", "        System.out.print(total);", "    }", "}");
        assertEquals("6", java(source));
        assertEquals(source, apply("Program.java", source, AUTO));
        for (var mode : MODES) assertEquals("6", java(apply("Program.java", source, mode)));
    }

    record Sample(String file, String text) {
        @Override public String toString() { return file; }
    }
    static Stream<Sample> supportedLanguages() {
        return Stream.of(
            new Sample("f.c", "void f() {\n    int value = 1;\n    consume(value);\n}"),
            new Sample("f.cpp", "void f() {\n    auto value = R\"x(first\n literal\n)x\";\n    consume(value);\n}"),
            new Sample("F.java", "class F {\n    void f() {\n        String value = \"text\";\n        consume(value);\n    }\n}"),
            new Sample("F.cs", "class F {\n    void Run() {\n        var value = @\"first\n literal\";\n        Consume(value);\n    }\n}"),
            new Sample("f.js", "function f() {\n    const value = `first\n literal`;\n    consume(value);\n}"),
            new Sample("f.ts", "function f() {\n    const value: string = `first\n literal`;\n    consume(value);\n}"),
            new Sample("f.go", "package main\nfunc f() {\n    value := `first\n literal`\n    consume(value)\n}"),
            new Sample("f.rs", "fn f() {\n    let value = r#\"first\n literal\"#;\n    consume(value);\n}"),
            new Sample("f.kt", "fun f() {\n    val value = \"\"\"first\n literal\"\"\"\n    consume(value)\n}"),
            new Sample("f.groovy", "def f() {\n    def value = '''first\n literal'''\n    consume(value)\n}"),
            new Sample("f.dart", "void f() {\n    var value = '''first\n literal''';\n    consume(value);\n}"),
            new Sample("f.proto", "syntax = \"proto3\";\nmessage Value {\n    string name = 1;\n    int32 count = 2;\n}"),
            new Sample("f.css", "main {\n    color: red;\n    padding: 1px;\n}"),
            new Sample("f.scss", "main {\n    color: red;\n    padding: 1px;\n}"),
            new Sample("f.json", "{\n    \"value\": [\n        1,\n        2\n    ]\n}"),
            new Sample("f.py", "def f(x):\n    match x:\n        case 1:\n            return f\"{x!r:>{2}}\"\n        case _:\n            return 'other'"),
            new Sample("f.sh", "f() {\n    value=first\n    printf '%s\\n' \"$value\"\n}\nf"));
    }

    @ParameterizedTest @MethodSource("supportedLanguages")
    void everyAutoformatLanguageHasAStableLiteralPreservingFixedPoint(Sample sample) throws Exception {
        var source = List.of(sample.text().split("\n", -1));
        assertEquals(source, apply(sample.file(), source, AUTO));
        var resized = apply(sample.file(), source, MODES.get(1));
        var formatted = apply(sample.file(), resized, AUTO);
        assertEquals(resized, formatted);
        assertEquals(formatted, apply(sample.file(), formatted, AUTO));
    }

    private static List<String> apply(String file, List<String> source, DocumentFormatSpec mode) throws Exception {
        var result = IndentationActionsTest.apply(file, source, mode);
        if (mode == AUTO) assertEquals(result, IndentationActionsTest.apply(file, result, mode), file + " must be idempotent");
        return result;
    }
    private String bash(List<String> lines) throws Exception {
        return execute(List.of("/bin/bash", "-c", String.join("\n", lines)));
    }
    private String java(List<String> lines) throws Exception {
        Path folder = Files.createTempDirectory(directory, "compiled-");
        Path source = Files.writeString(folder.resolve("Program.java"), String.join("\n", lines));
        var errors = new ByteArrayOutputStream();
        assertEquals(0, ToolProvider.getSystemJavaCompiler().run(null, null, errors,
            "-encoding", "UTF-8", "-d", folder.toString(), source.toString()), errors.toString(StandardCharsets.UTF_8));
        return execute(List.of(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp", folder.toString(), "Program"));
    }
    private static String execute(List<String> command) throws Exception {
        var process = new ProcessBuilder(command).start();
        try {
            assertTrue(process.waitFor(10, TimeUnit.SECONDS), "Oracle timed out");
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            String errors = new String(process.getErrorStream().readAllBytes(), StandardCharsets.UTF_8);
            assertEquals(0, process.exitValue(), errors); return output;
        } finally { process.destroyForcibly(); }
    }
}
