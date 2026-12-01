package dev.tuink.language;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.editor.document.*;
import dev.tuink.editor.language.*;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;

class IndentationCoverageTest {
    @Test void aStorageFailureDoesNotBecomeAnUnsupportedDialect() {
        var failure = new IOException("storage failure");
        var source = new ImmutableLineSource() {
            public int lineCount() { return 1; }
            public ImmutableText lineText(int line) { throw new AssertionError(); }
            public ImmutableText readLine(int line, TextReadOperation operation) throws IOException { throw failure; }
        };
        assertSame(failure, assertThrows(IOException.class, () -> LanguageModules.forFileName("f.py").assessIndentation(source,READ)));
    }
    @Test void aFinishedReadCannotAdmitAnUnsupportedStringGrammar() throws Exception {
        for (var sample : List.of(
            List.of("a.kt", "fun f() {", "  val a = \"${call(\"inner\")}\"", "}"),
            List.of("a.groovy", "void f() {", "  def a = \"${call(\"inner\")}\"", "}"),
            List.of("a.dart", "void f() {", "  var a = '${call('inner')}';", "}"),
            List.of("a.cs", "void F() {", "  var a = $\"{Call(\"inner\")}\";", "}"),
            List.of("a.cs", "void F() {", "  var a = $$\"\"\"{{Call(\"inner\")}}\"\"\";", "}"),
            List.of("a.py", "value = t\"future grammar\""))) {
            var module = LanguageModules.forFileName(sample.getFirst());
            var assessment = module.assessIndentation(ImmutableLineSources.fromStrings(sample.subList(1, sample.size())), READ);
            assertEquals(IndentationAssessment.Status.UNSUPPORTED, assessment.status(), sample.toString());
            assertThrows(IOException.class, assessment::requireComplete);
        }
    }
    @Test void literalCharactersAndUnderstoodTemplatesRemainSupported() throws Exception {
        for (var sample : List.of(List.of("a.kt", "val a = \"literal $name\""),
            List.of("a.groovy", "def a = '${literal}'"), List.of("a.js", "let a = `${call('inner')}`;"),
            List.of("a.py", "value = f\"{3!r:>{2}}\""), List.of("a.sql", "SELECT $tag$literal$tag$;"))) {
            var module = LanguageModules.forFileName(sample.getFirst());
            assertEquals(IndentationAssessment.Status.COMPLETE,
                module.assessIndentation(ImmutableLineSources.fromStrings(sample.subList(1, sample.size())), READ).status(), sample.toString());
        }
    }
    private static final TextReadOperation READ = new TextReadOperation() {
        public boolean cancelled() { return Thread.currentThread().isInterrupted(); }
        public void checkCancelled() throws java.io.InterruptedIOException { if (cancelled()) throw new java.io.InterruptedIOException(); }
    };
}
