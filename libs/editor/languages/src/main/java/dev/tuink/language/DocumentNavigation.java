package dev.tuink.language;

import dev.tuink.editor.document.*;
import dev.tuink.editor.language.*;
import dev.tuink.editor.language.LanguageNavigation.*;
import java.io.IOException;
import java.util.ArrayList;
import java.util.regex.Pattern;

/** Locates proven declarations and literal references without traversing a project. */
final class DocumentNavigation {
    private static final Pattern PYTHON = Pattern.compile("^[ \\t]*(?:async[ \\t]+)?(def|class)[ \\t]+");
    private static final Pattern SOURCE = Pattern.compile("(?:^|[;|&()])\\s*(?:source|\\.)\\s+(\"[^\"]*\"|'[^']*'|[^;|&<>()\"'\\s]+)(?=$|[;|&<>()\\s])");
    private DocumentNavigation() {}

    static LanguageNavigation scan(LanguageModule module, String file, DocumentView document, TextReadOperation operation) throws IOException {
        if (module.language() == LanguageId.MARKDOWN) return MarkdownNavigation.scan(document, operation);
        var symbols = new ArrayList<Symbol>();
        var references = new ArrayList<Reference>();
        var state = IndentationLexer.State.CODE;
        long units = 0;
        boolean limited = false;
        for (int row = 0; row < document.lineCount(); row++) {
            operation.checkCancelled();
            var borrowed = document.lineText(row);
            if (borrowed.length() > 65_536 || (units += borrowed.length() + 1L) > 2_000_000
                || symbols.size() + references.size() >= 4096) { limited = true; break; }
            String line = borrowed.toString();
            var parsed = IndentationLexer.scan(line, line.length(), file, state, true);
            if (parsed == null) { limited = true; break; }
            var previous = state;
            state = parsed.afterLine();
            if (previous.kind() != IndentationLexer.Kind.CODE || previous.template() != null || previous.heredocs().reading()) continue;
            String code = parsed.code();
            if (module.language() == LanguageId.PYTHON) {
                var declaration = PYTHON.matcher(code);
                if (declaration.find()) {
                    int start = declaration.end(), end = LanguageNames.identifierEnd(code, start);
                    if (end > start) symbols.add(new Symbol(code.substring(start, end), declaration.group(1),
                        new TextPosition(row, start), declaration.start(1)));
                }
            } else if (module.language() == LanguageId.SHELL) {
                var tokens = ShellTokens.read(code);
                var declaration = ShellTokens.function(tokens);
                if (declaration != null && shellBody(tokens, declaration.end())) {
                    var name = tokens.get(declaration.name());
                    if (line.substring(name.start(), name.end()).equals(name.text()))
                        symbols.add(new Symbol(name.text(), "function", new TextPosition(row, name.start()), name.start()));
                }
                var source = SOURCE.matcher(line);
                while (source.find() && references.size() + symbols.size() < 4096) {
                    int command = source.start();
                    // A raw separator inside an escaped argument or literal is not a command boundary.
                    char boundary = line.charAt(command);
                    if (";|&()".indexOf(boundary) >= 0 && code.charAt(command) != boundary) continue;
                    if (code.substring(command, source.start(1)).isBlank()) continue;
                    String path = source.group(1);
                    if (path.startsWith("\"") || path.startsWith("'")) path = path.substring(1, path.length() - 1);
                    if (path.isEmpty() || path.chars().anyMatch(c -> "$`*?[]\\".indexOf(c) >= 0)) continue;
                    // Relative shell references are accepted only with an explicit working-directory path.
                    if (!path.startsWith("/") && !path.startsWith("./") && !path.startsWith("../")) continue;
                    references.add(new Reference(path, "", new TextRange(new TextPosition(row, source.start()),
                        new TextPosition(row, source.end())), false));
                }
            }
        }
        return new LanguageNavigation(document.documentId(), document.revision(), symbols, references, limited);
    }

    private static boolean shellBody(java.util.List<ShellTokens.Token> tokens, int start) {
        return start == tokens.size() || switch (tokens.get(start).text()) {
            case "{", "(", "if", "for", "while", "until", "case", "select", "[[" -> true;
            default -> false;
        };
    }
}
