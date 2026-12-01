package dev.tuink.language;

import dev.tuink.editor.language.LanguageId;
import dev.tuink.editor.language.LanguageModule;
import dev.tuink.editor.language.LanguageModule.*;
import dev.tuink.editor.language.IndentationRole;
import dev.tuink.editor.language.IndentationRelation;
import dev.tuink.editor.language.IndentationAlignment;
import static dev.tuink.editor.language.IndentationAlignment.Kind.*;
import java.io.IOException;
import java.util.ArrayDeque;

    /** Keeps literal data and carries the opener's indentation change into continued lines. */
public final class LanguageIndentation implements LanguageModule.IndentationScan {
    private record Delimiter(char closing, IndentAnchor anchor, int row, int utf16, int prefix, int depth, int opening, boolean token) {}
    private final String fileName;
    private final LanguageId language;
    private final IndentationStructure structure;
    private final ArrayDeque<Delimiter> delimiters = new ArrayDeque<>();
    private IndentationLexer.State state = IndentationLexer.State.CODE;
    private IndentAnchor backslash;
    private int backslashRow = -1, backslashUtf16;
    private boolean joinsTokens;
    private IndentAnchor yamlScalar;
    private int uncertainLiteral = -1;
    private int tableGroup = -1, tableOwner = -2, tableDepth = -1;
    private char tableToken;
    private final CssValues cssValues;

    LanguageIndentation(String fileName, LanguageId language) {
        this.fileName = fileName;
        this.language = language;
        this.structure = new IndentationStructure(language);
        cssValues=language==LanguageId.CSS||language==LanguageId.SCSS?new CssValues(language==LanguageId.SCSS):null;
    }

    private LanguageIndentation(LanguageIndentation source) {
        fileName = source.fileName; language = source.language;
        structure = new IndentationStructure(source.structure);
        delimiters.addAll(source.delimiters);
        state = source.state; backslash = source.backslash;
        backslashRow = source.backslashRow; backslashUtf16 = source.backslashUtf16;
        joinsTokens = source.joinsTokens; yamlScalar = source.yamlScalar;
        uncertainLiteral = source.uncertainLiteral;
        tableGroup = source.tableGroup; tableOwner = source.tableOwner; tableDepth = source.tableDepth; tableToken = source.tableToken;
        cssValues=source.cssValues==null?null:new CssValues(source.cssValues);
    }

    @Override public LanguageIndentation copy() { return new LanguageIndentation(this); }

    @Override public LineIndent read(CharSequence line, int indent, long before, long after, int index) throws IOException {
        if (!IndentationLexer.needsContext(language)) return new LineIndent(indent == line.length(), false, indent < line.length(), null);
        var previous = state;
        if (language == LanguageId.PYTHON && previous.python() == null && indent < line.length() && line.charAt(indent) == '\f')
            throw new IOException("Python form-feed indentation needs a specialized layout parser on line " + (index + 1));
        if (previous.kind() != IndentationLexer.Kind.CODE || previous.template() != null || previous.heredocs().reading()) tableGroup = -1;
        boolean preserveJoin = indent == 0 && backslash != null && joinsTokens;
        var scan = IndentationLexer.scan(line, line.length(), fileName, state, true);
        if (scan == null) throw new IOException("Cannot safely read indentation context on line " + (index + 1));
        state = scan.afterLine();
        if (language == LanguageId.SHELL && !state.heredocs().commands().isEmpty()
            && !state.heredocs().reading() && !previous.heredocs().reading())
            throw new IOException("Multiline Shell command substitution needs a specialized literal boundary on line " + (index + 1));
        if (!scan.codeAtCursor() && state.kind() == IndentationLexer.Kind.CODE && state.template() == null
            && !previous.heredocs().reading() && uncertainLiteral < 0) uncertainLiteral = index;
        if (language == LanguageId.SHELL && previous.heredocs().reading()) return new LineIndent(true, true, false, null);
        if (language == LanguageId.YAML && previous.kind() == IndentationLexer.Kind.QUOTE) {
            return new LineIndent(indent == line.length(), true, false, yamlScalar);
        }
        boolean protectedPrefix = previous.kind() == IndentationLexer.Kind.QUOTE || previous.kind() == IndentationLexer.Kind.TEMPLATE
            || previous.kind() == IndentationLexer.Kind.BLOCK_COMMENT || previous.kind() == IndentationLexer.Kind.HTML_COMMENT
            || previous.template() != null;
        if(cssValues!=null)protectedPrefix|=cssValues.read(scan.code(),index);
        if (previous.kind() == IndentationLexer.Kind.YAML_BLOCK && state.kind() == IndentationLexer.Kind.YAML_BLOCK
            && scan.code().isBlank()) {
            return new LineIndent(indent == line.length(), true, false, yamlScalar);
        }
        String code = scan.code();
        if (language == LanguageId.SHELL) {
            int expansions = 0;
            for (int at = 0; at < code.length(); at++) {
                if (code.charAt(at) == '\\') at++;
                else if (code.startsWith("${", at)) { expansions++; at++; }
                else if (code.charAt(at) == '}' && expansions > 0) expansions--;
            }
            if (expansions > 0)
                throw new IOException("Multiline Shell parameter expansion needs a specialized data boundary on line " + (index + 1));
        }
        boolean literalStatement = previous.kind() == IndentationLexer.Kind.CODE && indent < line.length()
            && (line.charAt(indent) == '\'' || line.charAt(indent) == '"' || line.charAt(indent) == '`');
        IndentAnchor current = delimiters.isEmpty() ? backslash : delimiters.peek().anchor();
        boolean continued = protectedPrefix || current != null;
        if (!delimiters.isEmpty() && language != LanguageId.PYTHON && language != LanguageId.YAML
            && structure.scopeDepth() > delimiters.peek().depth()) continued = protectedPrefix;
        var analysis = structure.analyze(literalStatement && code.isBlank() ? " ".repeat(indent) + "literal" : code,
            before, indent, index, continued);
        code = analysis.code();
        String content = code.stripTrailing();
        var relation = analysis.relation();
        if (!delimiters.isEmpty() && language != LanguageId.PYTHON && language != LanguageId.YAML
            && relation.depth() > delimiters.peek().depth()) current = null;
        if (current != null) relation = new IndentationRelation(IndentationRole.ANCHOR, relation.region(),
            relation.depth(), delimiters.isEmpty() ? backslashRow : delimiters.peek().row(),
            delimiters.isEmpty() ? backslashUtf16 : content.stripLeading().startsWith(String.valueOf(delimiters.peek().closing()))
                ? delimiters.peek().prefix() : delimiters.peek().utf16(), before - current.before(), relation.certain());
        IndentationAlignment alignment = null;
        if (current != null) {
            tableGroup = -1;
            var delimiter = delimiters.peek();
            boolean closing = delimiter != null && content.stripLeading().startsWith(String.valueOf(delimiter.closing()));
            alignment = new IndentationAlignment(closing ? CLOSING : delimiter != null && delimiter.token() ? TOKEN : HANGING,
                delimiter == null ? backslashRow : delimiter.row(), delimiter == null ? -1 : closing ? delimiter.opening() : delimiter.utf16());
        } else if (relation.role() == IndentationRole.OFFSET && relation.certain()) {
            tableGroup = -1;
            alignment = new IndentationAlignment(BRANCH, relation.ownerLine(), branchToken(code, indent));
        } else if (relation.certain() && language != LanguageId.PYTHON && language != LanguageId.YAML) {
            int token = tableToken(code, indent);
            if (token >= 0) {
                char marker = code.charAt(token);
                if (tableGroup < 0 || tableOwner != relation.ownerLine() || tableDepth != relation.depth() || tableToken != marker) tableGroup = index;
                tableOwner = relation.ownerLine(); tableDepth = relation.depth(); tableToken = marker;
                alignment = new IndentationAlignment(TABLE, tableGroup, token);
            } else if (!content.isBlank()) tableGroup = -1;
        }
        if (current != null) after = Math.max(0, current.after() + before - current.before());
        var anchor = new IndentAnchor(before, after);
        if (state.kind() == IndentationLexer.Kind.YAML_BLOCK
            || language == LanguageId.YAML && state.kind() == IndentationLexer.Kind.QUOTE) yamlScalar = anchor;
        boolean continues = state.kind() == IndentationLexer.Kind.CODE && state.template() == null
            && (content.endsWith("\\") && (language == LanguageId.PYTHON || language == LanguageId.SHELL
            || language == LanguageId.C || language == LanguageId.CPP) || operatorContinuation(content));
        if (continues) {
            if (backslash == null) { backslash = anchor; backslashRow = index; backslashUtf16 = indent; }
        } else backslash = null;
        joinsTokens = content.endsWith("\\") && content.length() > 1 && !Character.isWhitespace(content.charAt(content.length() - 2));
        if (language != LanguageId.JSON) {
            for (int column = indent; column < content.length(); column++) {
                char character = content.charAt(column);
                if (language == LanguageId.SHELL && structure.blockParenthesis(column)) continue;
                char closing = switch (character) {
                    case '(' -> ')';
                    case '[' -> language == LanguageId.SHELL ? '\0' : ']';
                    case '{' -> language == LanguageId.PYTHON || language == LanguageId.YAML ? '}' : '\0';
                    default -> '\0';
                };
                if (closing != '\0') {
                    if (delimiters.size() >= 128) throw new IOException("Indentation context is too deeply nested on line " + (index + 1));
                    int target = column + 1;
                    while (target < content.length() && Character.isWhitespace(content.charAt(target))) target++;
                    delimiters.push(new Delimiter(closing, anchor, index, target, indent, analysis.continuationDepth(), column,
                        target < content.length() && content.charAt(target) != closing));
                } else if (!delimiters.isEmpty() && delimiters.peek().closing() == character) delimiters.pop();
            }
        }
        // A protected prefix still owns syntax after its closing delimiter (for example Python's triple quote followed by ')').
        // Only editing eligibility is suppressed; lexical and continuation state has already advanced through the whole line.
        return protectedPrefix ? new LineIndent(true, false, false, null)
            : preserveJoin ? new LineIndent(true, true, false, null)
            : new LineIndent(indent == line.length(), false, literalStatement || !content.isBlank(), current, relation, alignment);
    }

    private static int branchToken(String code, int start) {
        for (int i = start; i < code.length(); i++) if (code.charAt(i) == ')' || code.charAt(i) == ':') return i;
        return -1;
    }

    private static int tableToken(String code, int start) {
        int nesting = 0;
        for (int i = start; i < code.length(); i++) {
            char c = code.charAt(i);
            if (c == '(' || c == '[' || c == '{') nesting++;
            else if (c == ')' || c == ']' || c == '}') nesting--;
            else if (nesting == 0 && (c == ':' || c == ',' || c == '=' && (i + 1 >= code.length() || code.charAt(i + 1) != '=')
                && (i == start || "=!<>+-*/%&|^".indexOf(code.charAt(i - 1)) < 0))) return i;
        }
        return -1;
    }

    @Override public java.util.Set<Integer> activeOwners() {
        var owners = new java.util.HashSet<>(structure.activeOwners());
        for (var delimiter : delimiters) owners.add(delimiter.row());
        if (backslash != null) owners.add(backslashRow);
        return owners;
    }

    private boolean operatorContinuation(String code) {
        if (code.isBlank() || language == LanguageId.PYTHON || language == LanguageId.SHELL || language == LanguageId.YAML
            || code.endsWith("++") || code.endsWith("--")) return false;
        if (code.endsWith(":")) return language == LanguageId.CSS || language == LanguageId.SCSS || language == LanguageId.JSON
            || language == LanguageId.JAVASCRIPT || language == LanguageId.TYPESCRIPT;
        return switch (language) {
            case C, CPP, JAVA, CSHARP, JAVASCRIPT, TYPESCRIPT, GROOVY, GO, RUST, KOTLIN, PROTO, DART ->
                code.endsWith("=>") || code.endsWith("->") || "=+-*/%&|^?.".indexOf(code.charAt(code.length() - 1)) >= 0;
            default -> false;
        };
    }

    @Override public void finish() throws IOException {
        if (!state.heredocs().pending().isEmpty()) throw new IOException("Unclosed heredoc " + state.heredocs().pending().get(0).text());
        if (!state.heredocs().commands().isEmpty() || state.heredocs().arithmetic() != 0 || state.heredocs().quote() != '\0')
            throw new IOException("Unclosed Shell substitution, arithmetic or quote prevents indentation conversion");
        if (uncertainLiteral >= 0) throw new IOException("Unclosed single-line literal prevents indentation conversion on line " + (uncertainLiteral + 1));
        if (state.kind() != IndentationLexer.Kind.CODE && state.kind() != IndentationLexer.Kind.YAML_BLOCK || state.template() != null)
            throw new IOException("Unclosed literal or comment prevents indentation conversion");
        if (!delimiters.isEmpty()) throw new IOException("Unclosed continuation prevents indentation conversion");
    }
    @Override public void finishFormatting() throws IOException {
        finish(); structure.finish();
        if (state.kind() != IndentationLexer.Kind.CODE || state.template() != null)
            throw new IOException("Unclosed literal or comment prevents indentation formatting");
        if (!delimiters.isEmpty()) throw new IOException("Unclosed continuation prevents indentation formatting");
    }
}
