package dev.tuink.language;

import dev.tuink.editor.format.IndentationPolicy;
import dev.tuink.editor.highlight.SyntaxHighlighter;
import dev.tuink.editor.language.*;
import dev.tuink.highlight.regex.RegexHighlighter;
import java.util.Locale;

/** Shared factory for document, editing and presentation language consumers. */
public final class LanguageModules {
    private LanguageModules() {}

    public static LanguageModule forFileName(String name) {
        return new Module(name, LanguageRegistry.forFileName(name));
    }

    public static LanguageModule detect(String name, CharSequence firstLine) {
        var language = LanguageRegistry.detect(name, firstLine);
        return new Module(effectiveName(name, language), language, name);
    }

    public static String effectiveName(String name, CharSequence firstLine) {
        return effectiveName(name, LanguageRegistry.detect(name, firstLine));
    }

    private static String effectiveName(String name, LanguageId language) {
        String syntaxName = name;
        if (LanguageRegistry.forFileName(name) == LanguageId.UNKNOWN && language != LanguageId.UNKNOWN) {
            syntaxName = switch (language) {
                case SHELL -> "document.sh";
                case PYTHON -> "document.py";
                case JAVASCRIPT -> "document.js";
                case RUBY -> "document.rb";
                case PERL -> "document.pl";
                default -> name;
            };
        }
        return syntaxName;
    }

    public static SyntaxHighlighter forLanguageTag(String tag) {
        return RegexHighlighter.forLanguageTag(tag);
    }

    private record Module(String name, LanguageId language, String originalName) implements LanguageModule {
        private Module(String name, LanguageId language) { this(name, language, name); }
        @Override public SyntaxHighlighter highlighter(boolean embeddedCode) {
            if (language == LanguageId.MARKDOWN) return RegexHighlighter.forMarkdownDocument(embeddedCode);
            return RegexHighlighter.forLanguage(language);
        }
        @Override public boolean supportsIndentation(IndentationPolicy policy) {
            if (policy == IndentationPolicy.KEEP) return true;
            var capabilities = indentationCapabilities();
            return capabilities.columns() && (policy != IndentationPolicy.TABS || capabilities.tabs());
        }
        @Override public IndentationCapabilities indentationCapabilities() {
            String lower = originalName == null ? "" : originalName.toLowerCase(Locale.ROOT);
            if (lower.endsWith(".tsv") || lower.endsWith(".f") || lower.endsWith(".for") || lower.endsWith(".cob") || lower.endsWith(".cbl"))
                return IndentationCapabilities.protectedData("Leading columns or fields are significant in this format");
            if (lower.endsWith(".sass") || lower.endsWith(".pug") || lower.endsWith(".jade") || lower.endsWith(".hs")
                || lower.endsWith(".lhs") || lower.endsWith(".fs") || lower.endsWith(".fsx") || lower.endsWith(".fsi"))
                return IndentationCapabilities.protectedData("This layout-sensitive dialect needs a specialized indentation parser");
            if (lower.endsWith(".jsx") || lower.endsWith(".tsx") || language == LanguageId.PHP)
                return IndentationCapabilities.protectedData("Embedded text boundaries need a specialized indentation parser");
            if (language == LanguageId.RUBY || language == LanguageId.PERL || language == LanguageId.SWIFT)
                return IndentationCapabilities.protectedData("This language's heredoc or raw-literal dialect needs a specialized indentation parser");
            return switch (language) {
                case DIFF, CSV, MAKEFILE -> IndentationCapabilities.protectedData("This format has significant data or syntax in its leading prefix");
                case SCALA -> IndentationCapabilities.protectedData("Scala layout mode is not established; structural conversion is unavailable");
                case YAML -> new IndentationCapabilities(true, true, false, false, true, "YAML autoformat needs a complete container analysis");
                case MARKDOWN -> new IndentationCapabilities(true, true, false, true, true, "Markdown autoformat needs a complete container analysis");
                case HTML, XML -> IndentationCapabilities.protectedData("Text nodes and mixed content may contain significant whitespace");
                case INI, CONFIG, PROPERTIES, ENV, GIT_IGNORE, EDITORCONFIG ->
                    IndentationCapabilities.protectedData("Leading whitespace or continuation values may be data in this configuration dialect");
                case UNKNOWN, PLAIN_TEXT, GIT_COMMIT -> new IndentationCapabilities(true, false, false, true, false,
                    "The format has no established structural indentation rules");
                case DOCKERFILE, TOML, SQL ->
                    new IndentationCapabilities(true, true, false, true, false, "Autoformat is unavailable for this syntax or dialect");
                default -> new IndentationCapabilities(true, true, true, true, language == LanguageId.PYTHON, "");
            };
        }
        @Override public int tabColumns(int sourceStep) {
            return language == LanguageId.PYTHON ? 8 : language == LanguageId.MARKDOWN ? 4 : sourceStep;
        }
        @Override public boolean requiresWholeLevels(int sourceStep, int targetStep) {
            return language == LanguageId.PYTHON || language == LanguageId.YAML && targetStep < sourceStep;
        }
        @Override public IndentationAssessment assessIndentation(dev.tuink.editor.document.ImmutableLineSource source,
                dev.tuink.editor.document.TextReadOperation operation) throws java.io.IOException {
            return language == LanguageId.YAML || language == LanguageId.MARKDOWN
                ? dev.tuink.language.structure.StructuredLanguages.assess(language, source, operation)
                : IndentationIntegrity.assess(this, source, operation);
        }
        @Override public IndentationScan indentation() {
            return switch (language) {
                case MARKDOWN -> new MarkdownIndentation();
                case HTML, XML, DOCKERFILE -> new EmbeddedIndentation(name, language);
                default -> new LanguageIndentation(name, language);
            };
        }
        @Override public LanguageNavigation navigation(dev.tuink.editor.document.DocumentView document,
                dev.tuink.editor.document.TextReadOperation operation) throws java.io.IOException {
            return DocumentNavigation.scan(this, name, document, operation);
        }
    }
}
