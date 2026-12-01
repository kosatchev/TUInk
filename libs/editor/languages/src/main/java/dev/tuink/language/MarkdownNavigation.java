package dev.tuink.language;

import dev.tuink.editor.document.DocumentView;
import dev.tuink.editor.document.TextReadOperation;
import dev.tuink.editor.language.LanguageNavigation;
import dev.tuink.language.structure.MarkdownStructure;
import java.io.IOException;

/** Navigation shares the canonical Markdown semantics used by Preview and edit validation. */
final class MarkdownNavigation {
    private MarkdownNavigation() {}
    static LanguageNavigation scan(DocumentView document, TextReadOperation operation) throws IOException {
        return MarkdownStructure.navigation(document, operation);
    }
}
