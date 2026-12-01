package dev.tuink.language.structure;

import dev.tuink.editor.document.*;
import dev.tuink.editor.language.*;
import java.io.IOException;
import java.util.Map;

/** Concrete parsers stay behind portable contracts; successful admission always validates the full candidate. */
public final class StructuredLanguages {
    private StructuredLanguages() {}
    public static IndentationAssessment assess(LanguageId language, ImmutableLineSource source, TextReadOperation operation)
            throws IOException {
        try {
            return switch (language) {
                case YAML -> YamlStructure.assess(source, operation);
                case MARKDOWN -> MarkdownStructure.assess(source, operation);
                default -> IndentationAssessment.refused(IndentationAssessment.Status.UNSUPPORTED,
                    "No complete semantic parser for " + language);
            };
        } catch (StructureInput.Unsupported unsupported) {
            operation.checkCancelled();
            return IndentationAssessment.refused(IndentationAssessment.Status.UNSUPPORTED, unsupported.getMessage());
        } catch (StructureInput.Limit limit) {
            operation.checkCancelled();
            return IndentationAssessment.refused(IndentationAssessment.Status.LIMITED, limit.getMessage());
        } catch (StructureInput.Invalid failure) {
            operation.checkCancelled();
            return IndentationAssessment.refused(IndentationAssessment.Status.INVALID, failure.getMessage());
        }
    }
}
