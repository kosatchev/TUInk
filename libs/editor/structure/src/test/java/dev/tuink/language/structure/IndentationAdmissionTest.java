package dev.tuink.language.structure;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.editor.document.*;
import dev.tuink.editor.language.*;
import java.io.*;
import java.util.List;
import org.junit.jupiter.api.Test;

class IndentationAdmissionTest {
    private static final TextReadOperation READ = new TextReadOperation() {
        public void checkCancelled() throws InterruptedIOException { if (cancelled()) throw new InterruptedIOException(); }
        public boolean cancelled() { return Thread.currentThread().isInterrupted(); }
    };
    private static ImmutableLineSource lines(String... lines) { return ImmutableLineSources.fromStrings(List.of(lines)); }
    @Test void storageErrorsAndCancellationAreNotReportedAsInvalidDocuments() {
        var failure = new IOException("storage failure");
        var source = new ImmutableLineSource() {
            public int lineCount() { return 1; }
            public ImmutableText lineText(int line) { throw new AssertionError("Use worker reads"); }
            public ImmutableText readLine(int line, TextReadOperation operation) throws IOException { throw failure; }
        };
        for (var language : List.of(LanguageId.YAML, LanguageId.MARKDOWN))
            assertSame(failure, assertThrows(IOException.class, () -> StructuredLanguages.assess(language, source, READ)));
        var stop = new TextReadOperation() {
            public boolean cancelled() { return true; }
            public void checkCancelled() throws InterruptedIOException { throw new InterruptedIOException("cancelled"); }
        };
        assertThrows(InterruptedIOException.class, () -> StructuredLanguages.assess(LanguageId.YAML, lines("a: ["), stop));
    }
    @Test void completeAdmissionRejectsAValidButDifferentYamlValue() throws Exception {
        var admission = StructuredLanguages.assess(LanguageId.YAML, lines("- a:", "  b: 2"), READ);
        assertEquals(IndentationAssessment.Status.COMPLETE, admission.status());
        assertDoesNotThrow(() -> admission.validate(lines("- a:", "  b: 2"), READ));
        assertThrows(IOException.class, () -> admission.validate(lines("- a:", "    b: 2"), READ));
    }
    @Test void completeAdmissionRejectsMarkdownWithDifferentNesting() throws Exception {
        var admission = StructuredLanguages.assess(LanguageId.MARKDOWN, lines("- - one", "  - two"), READ);
        assertEquals(IndentationAssessment.Status.COMPLETE, admission.status());
        assertThrows(IOException.class, () -> admission.validate(lines("- - one", "    - two"), READ));
    }
    @Test void partialOrInvalidAnalysisCannotAuthorizeAnEdit() throws Exception {
        var limited = StructuredLanguages.assess(LanguageId.YAML, lines("value: " + "x".repeat(65_537)), READ);
        assertEquals(IndentationAssessment.Status.LIMITED, limited.status());
        assertThrows(IOException.class, limited::requireComplete);
        assertThrows(IOException.class, () -> limited.validate(lines("other: value"), READ));
        var invalid = StructuredLanguages.assess(LanguageId.YAML, lines("a: [unfinished"), READ);
        assertEquals(IndentationAssessment.Status.INVALID, invalid.status());
        assertThrows(IOException.class, invalid::requireComplete);
    }
    @Test void denseAndDeepStructuresAreRefusedBeforeTreeAllocation() throws Exception {
        var denseYaml = java.util.Collections.nCopies(101, "- [" + "0,".repeat(1000) + "0]");
        assertEquals(IndentationAssessment.Status.LIMITED,
            StructuredLanguages.assess(LanguageId.YAML, ImmutableLineSources.fromStrings(denseYaml), READ).status());
        assertEquals(IndentationAssessment.Status.LIMITED,
            StructuredLanguages.assess(LanguageId.YAML, lines("[".repeat(97) + "0" + "]".repeat(97)), READ).status());
        assertEquals(IndentationAssessment.Status.LIMITED,
            StructuredLanguages.assess(LanguageId.MARKDOWN, lines("*".repeat(50_001)), READ).status());
        var denseMarkdown = StructuredLanguages.assess(LanguageId.MARKDOWN,
            ImmutableLineSources.fromStrings(java.util.Collections.nCopies(21, "- ".repeat(2500) + "x")), READ);
        assertEquals(IndentationAssessment.Status.LIMITED, denseMarkdown.status());
        assertTrue(denseMarkdown.explanation().contains("potential node"), "Dense containers must be refused before allocating their tree");
        assertEquals(IndentationAssessment.Status.LIMITED,
            StructuredLanguages.assess(LanguageId.MARKDOWN,
                ImmutableLineSources.fromStrings(java.util.Collections.nCopies(100_001, "")), READ).status());
    }
}
