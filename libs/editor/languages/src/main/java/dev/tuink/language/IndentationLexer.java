package dev.tuink.language;

import dev.tuink.editor.language.LanguageId;
import java.util.Arrays;

/** Small lexical guard for editing decisions, independent of presentation syntax rules. */
public final class IndentationLexer {
    private static final int MAX_NESTING = 128;
    private static final int MAX_DELIMITER = 128;

    private IndentationLexer() {}

    public enum Kind { CODE, BLOCK_COMMENT, HTML_COMMENT, QUOTE, TEMPLATE, YAML_BLOCK }

    public record State(Kind kind, String close, boolean escapes, boolean doubled, boolean multiline,
                 int depth, int indent, Template template, Parenthesis parentheses,
                 boolean regexAllowed, boolean pendingControl, boolean certainPrefix, ShellHereDocuments.State heredocs,
                 PythonStrings.Context python,boolean slashCertain) {
        public State(Kind kind,String close,boolean escapes,boolean doubled,boolean multiline,int depth,int indent,
                     Template template,Parenthesis parentheses,boolean regexAllowed,boolean pendingControl,
                     boolean certainPrefix,ShellHereDocuments.State heredocs,PythonStrings.Context python) {
            this(kind,close,escapes,doubled,multiline,depth,indent,template,parentheses,regexAllowed,pendingControl,certainPrefix,heredocs,python,true);
        }
        public State(Kind kind, String close, boolean escapes, boolean doubled, boolean multiline, int depth, int indent,
                     Template template, Parenthesis parentheses, boolean regexAllowed, boolean pendingControl,
                     boolean certainPrefix, ShellHereDocuments.State heredocs) {
            this(kind, close, escapes, doubled, multiline, depth, indent, template, parentheses, regexAllowed, pendingControl,
                certainPrefix, heredocs, null);
        }
        public static final State CODE = new State(Kind.CODE, "", false, false, false, 0, 0, null, null, true, false, true, ShellHereDocuments.State.EMPTY);

        public int weight() {
            return 1 + close.length() + (template == null ? 0 : template.depth())
                + (parentheses == null ? 0 : parentheses.depth()) + heredocs.weight() + PythonStrings.weight(python);
        }
    }

    public record Template(int braces, Template parent, int depth) {
        public Template(int braces, Template parent) { this(braces, parent, parent == null ? 1 : parent.depth() + 1); }
    }

    public record Parenthesis(boolean control, Parenthesis parent, int depth) {
        public Parenthesis(boolean control, Parenthesis parent) { this(control, parent, parent == null ? 1 : parent.depth() + 1); }
    }

    public record Result(State afterLine, boolean codeAtCursor, String code) {}

    public static boolean needsContext(LanguageId language) {
        return switch (language) {
            case UNKNOWN, PLAIN_TEXT, CSV, DIFF, GIT_COMMIT, MARKDOWN -> false;
            default -> true;
        };
    }

    /** The caller charges the bounded prefix length before requesting a code array. */
    public static Result scan(CharSequence text, int end, String file, State before, boolean produceCode) {
        if (end < 0 || end > text.length() || end > 65_536) {
            return null;
        }
        LanguageId language = LanguageProfiles.language(file);
        if (language == LanguageId.PYTHON) return PythonStrings.scan(text, end, before, produceCode);
        boolean cFamily=language==LanguageId.C||language==LanguageId.CPP;
        boolean rawBefore=language==LanguageId.CPP&&before.kind()==Kind.QUOTE&&!before.escapes()&&before.close().startsWith(")");
        if(language==LanguageId.JAVA&&LiteralDelimiters.javaSyntaxEscape(text,end)
            ||cFamily&&!rawBefore&&LiteralDelimiters.cTrigraph(text,end))return null;
        int splice=cFamily?LiteralDelimiters.cSplice(text,end):-1;
        CommentSyntaxProfile comments = LanguageProfiles.resolveCommentSyntax(file);
        Scan scan = new Scan(text, end, produceCode, before);
        if (language == LanguageId.SHELL) {
            var shell = ShellHereDocuments.scan(text.subSequence(0, end), before.heredocs());
            if (!shell.problem().isEmpty()) return null;
            scan.heredocs = shell.state();
            if(shell.commentAt()>=0){scan.mask(shell.commentAt(),end);end=shell.commentAt();}
            if (shell.body()) {
                scan.mask(0, end);
                return new Result(new State(before.kind(), before.close(), before.escapes(), before.doubled(),
                    before.multiline(), before.depth(), before.indent(), before.template(), before.parentheses(),
                    before.regexAllowed(), before.pendingControl(), before.certainPrefix(), shell.state()), false,
                    produceCode ? " ".repeat(end) : null);
            }
        }
        if (scan.kind == Kind.YAML_BLOCK) {
            int first = leading(text, end);
            if (first == end) {
                scan.mask(0, end);
                return scan.result();
            }
            int required = scan.indent < 0 ? scan.depth + 1 : scan.indent;
            if (first < required) {
                scan.kind = Kind.CODE;
            } else {
                if (scan.indent < 0) scan.indent = first;
                scan.mask(0, end);
                return scan.result();
            }
        }
        boolean nestedComments = switch (language) {
            case RUST, KOTLIN, SWIFT, SCALA -> true;
            default -> false;
        };
        boolean javascript = language == LanguageId.JAVASCRIPT || language == LanguageId.TYPESCRIPT;
        if(javascript)for(int at=0;at<end;at++)if(text.charAt(at)=='\u2028'||text.charAt(at)=='\u2029')return null;
        boolean ambiguousSlash = LanguageProfiles.hasAmbiguousSlashSyntax(file);
        while (scan.index < end) {
            int index = scan.index;
            char current = text.charAt(index);
            if (scan.kind == Kind.BLOCK_COMMENT || scan.kind == Kind.HTML_COMMENT) {
                String opening = scan.kind == Kind.BLOCK_COMMENT ? "/*" : "<!--";
                if (starts(text, index, end, scan.close)) {
                    scan.mask(index, index + scan.close.length());
                    scan.index += scan.close.length();
                    if (--scan.depth == 0) scan.kind = Kind.CODE;
                } else if (nestedComments && scan.kind == Kind.BLOCK_COMMENT && starts(text, index, end, opening)) {
                    if (++scan.depth > MAX_NESTING) return null;
                    scan.mask(index, index + opening.length());
                    scan.index += opening.length();
                } else if(language==LanguageId.SQL&&starts(text,index,end,"/*")) {
                    return null; // SQL dialects disagree about nested comments.
                } else {
                    scan.mask(index, ++scan.index);
                }
                continue;
            }
            if (scan.kind == Kind.QUOTE) {
                if(language==LanguageId.SCSS&&starts(text,index,end,"#{"))return null;
                // Nested interpolation needs its own grammar. Finishing this lexical pass must
                // not authorize editing when its string boundaries are not understood.
                if (current == '$' && starts(text, index, end, "${")
                    && ((language == LanguageId.KOTLIN || language == LanguageId.GROOVY) && scan.close.startsWith("\"")
                        || language == LanguageId.DART)) return null;
                if(language==LanguageId.SQL&&!scan.escapes&&current=='\\'&&(scan.close.equals("'")||scan.close.equals("\""))) {
                    int tail=index;while(tail<end&&text.charAt(tail)=='\\')tail++;
                    if((tail-index)%2!=0&&starts(text,tail,end,scan.close))return null;
                    scan.index=tail;
                } else if (scan.escapes && current == '\\') {
                    scan.continuedQuote = index + 1 == end;
                    scan.index = Math.min(end, index + 2);
                } else if (starts(text, index, end, scan.close)) {
                    scan.index += scan.close.length();
                    // Raw bodies undo preprocessing, but translation resumes after their closing delimiter.
                    if(language==LanguageId.CPP&&!scan.escapes&&scan.close.startsWith(")")
                        &&LiteralDelimiters.cTrigraph(text,scan.index,end))return null;
                    if((language==LanguageId.TOML||language==LanguageId.KOTLIN)&&scan.close.length()==3) {
                        while(scan.index<end&&text.charAt(scan.index)==current)scan.index++;
                        if(language==LanguageId.TOML&&scan.index-index>5)return null;
                    }
                    if (scan.doubled && starts(text, scan.index, end, scan.close)) {
                        scan.index += scan.close.length();
                    } else {
                        scan.kind = Kind.CODE;
                        scan.regexAllowed = false;
                        scan.slashCertain=true;
                    }
                } else {
                    scan.index++;
                }
                scan.mask(index, scan.index);
                continue;
            }
            if (scan.kind == Kind.TEMPLATE) {
                if (current == '\\') {
                    scan.index = Math.min(end, index + 2);
                } else if (current == '`') {
                    scan.template = scan.template.parent();
                    scan.kind = Kind.CODE;
                    scan.regexAllowed = false;
                    scan.slashCertain=true;
                    scan.index++;
                } else if (starts(text, index, end, "${")) {
                    scan.template = new Template(1, scan.template.parent());
                    scan.kind = Kind.CODE;
                    scan.regexAllowed = true;
                    scan.index += 2;
                } else {
                    scan.index++;
                }
                scan.mask(index, scan.index);
                continue;
            }
            boolean inTemplate = scan.template != null;
            if (inTemplate) scan.mask(index, index + 1);
            boolean separated = index == 0 || Character.isWhitespace(text.charAt(index - 1));
            if(javascript&&index==0&&starts(text,index,end,"#!")){scan.mask(index,end);break;}
            if(javascript&&(starts(text,index,end,"<!--")||starts(text,index,end,"-->")))return null;
            if((language==LanguageId.CSS||language==LanguageId.SCSS)&&current=='\\'
                ||language==LanguageId.SCSS&&starts(text,index,end,"#{"))return null;
            if(language==LanguageId.SHELL&&current=='\\'&&index+1<end) {
                scan.mask(index,index+2);scan.literal(index);scan.index+=2;continue;
            }
            if (language == LanguageId.SHELL && starts(text, index, end, "${")) {
                int finish = ShellParameterExpansion.end(text, index, end);
                if (finish < 0) return null;
                scan.mask(index, finish); scan.literal(index); scan.index = finish; continue;
            }
            if(language==LanguageId.SQL&&(current=='#'||starts(text,index,end,"--")&&index+2<end&&text.charAt(index+2)>32
                ||starts(text,index,end,"/*!")))return null;
            if (comments.hashLine() && language!=LanguageId.SHELL && current == '#' && (language != LanguageId.YAML || separated)
                || comments.semicolonLine() && current == ';' && separated
                || comments.slashLine() && starts(text, index, end, "//")
                || comments.dashDashLine() && starts(text, index, end, "--")) {
                if(cFamily&&splice>=0)return null; // Translation joins a // comment to the following physical line.
                scan.mask(index, end);
                break;
            }
            if (comments.slashBlock() && starts(text, index, end, "/*")
                || comments.htmlBlock() && starts(text, index, end, "<!--")) {
                boolean slash = text.charAt(index) == '/';
                scan.kind = slash ? Kind.BLOCK_COMMENT : Kind.HTML_COMMENT;
                scan.close = slash ? "*/" : "-->";
                scan.depth = 1;
                scan.index += slash ? 2 : 4;
                scan.mask(index, scan.index);
                continue;
            }
            if (javascript && current == '`') {
                if (scan.template != null && scan.template.depth() >= MAX_NESTING) return null;
                scan.template = new Template(0, scan.template);
                scan.kind = Kind.TEMPLATE;
                scan.mask(index, ++scan.index);
                continue;
            }
            if (language == LanguageId.YAML && (current == '|' || current == '>')
                && yamlScalarStart(text, index)
                && yamlBlockTail(text, index + 1, end)) {
                scan.kind = Kind.YAML_BLOCK;
                scan.depth = yamlBlockParentIndent(text, index);
                scan.indent = -1;
                for (int at = index + 1; at < end && !Character.isWhitespace(text.charAt(at)); at++) {
                    if (text.charAt(at) >= '1' && text.charAt(at) <= '9') scan.indent = scan.depth + text.charAt(at) - '0';
                }
                scan.mask(index, end);
                break;
            }
            if (language == LanguageId.SQL && current == '$') {
                String delimiter = LiteralDelimiters.sqlDollar(text, index, end);
                if (delimiter != null) {
                    scan.openQuote(delimiter, false, false, true, index + delimiter.length());
                    scan.mask(index, scan.index);
                    scan.literal(index);
                    continue;
                }
                if(LiteralDelimiters.sqlDollarStart(text,index,end))return null;
            }
            if (language == LanguageId.SQL && (current == '[' || current == '`'
                || sqlAlternativeQuote(text, index, end))) return null;
            if (language == LanguageId.DART && current == 'r' && index + 1 < end
                && (text.charAt(index + 1) == '\'' || text.charAt(index + 1) == '"')) return null;
            int rawDelimiterStart = language == LanguageId.CPP||language==LanguageId.C ? cppRawDelimiterStart(text, index, end) : -1;
            if (rawDelimiterStart >= 0) {
                if(language==LanguageId.C)return null; // .h also denotes C++ headers; do not treat a possible raw body as C code.
                int opening = rawDelimiterStart;
                while (opening < end && opening - rawDelimiterStart <= 16 && text.charAt(opening) != '('
                    && !Character.isWhitespace(text.charAt(opening)) && text.charAt(opening) != '\\'
                    && text.charAt(opening) != ')') opening++;
                if (opening < end && text.charAt(opening) == '(' && opening - rawDelimiterStart <= 16) {
                    scan.openQuote(")" + text.subSequence(rawDelimiterStart, opening) + "\"", false, false, true, opening + 1);
                    scan.mask(index, scan.index);
                    scan.literal(index);
                    continue;
                }
            }
            var rustRaw = language == LanguageId.RUST ? LiteralDelimiters.rustRaw(text, index, end) : null;
            if (rustRaw != null) {
                if (rustRaw.hashes() + 1 > MAX_DELIMITER) return null;
                scan.openQuote("\"" + "#".repeat(rustRaw.hashes()), false, false, true, rustRaw.quote() + 1);
                scan.mask(index, scan.index);
                scan.literal(index);
                continue;
            }
            if (language == LanguageId.CPP && Character.isDigit(current)) {
                scan.index++;
                while (scan.index < end) {
                    char digit = text.charAt(scan.index);
                    if (Character.isLetterOrDigit(digit) || digit == '_' || digit == '.') {
                        scan.index++;
                    } else if (digit == '\'' && scan.index + 1 < end
                        && Character.isLetterOrDigit(text.charAt(scan.index + 1))) {
                        scan.mask(scan.index, scan.index + 1);
                        scan.index++;
                    } else {
                        break;
                    }
                }
                scan.regexAllowed = false;
                scan.pendingControl = false;
                continue;
            }
            if (current == '\'' || current == '"' || current == '`' && (language == LanguageId.GO || language == LanguageId.SHELL || language==LanguageId.KOTLIN)) {
                if (language == LanguageId.CSHARP && current == '"' && index > 0
                    && (text.charAt(index - 1) == '$' || text.charAt(index - 1) == '@' && index > 1 && text.charAt(index - 2) == '$')) return null;
                if (language == LanguageId.YAML && !yamlScalarStart(text, index)) {
                    scan.index++;
                    continue;
                }
                if (current == '\'' && language == LanguageId.RUST) {
                    int lifetime = index + 1;
                    while (lifetime < end && Character.isUnicodeIdentifierPart(text.charAt(lifetime))) lifetime++;
                    if (lifetime > index + 1 && (lifetime == end || text.charAt(lifetime) != '\'')) {
                        scan.index = lifetime;
                        continue;
                    }
                }
                boolean triple = switch (language) {
                    case PYTHON, TOML, GROOVY, DART -> current != '`';
                    case JAVA, KOTLIN, SCALA, SWIFT, CSHARP -> current == '"';
                    default -> false;
                };
                String delimiter = String.valueOf(current);
                int length = triple && starts(text, index, end, delimiter.repeat(3)) ? 3 : 1;
                if (language == LanguageId.CSHARP && length == 3) {
                    while (index + length < end && text.charAt(index + length) == current) length++;
                    if (length > MAX_DELIMITER) return null;
                }
                boolean verbatim = language == LanguageId.CSHARP && current == '"' && index > 0
                    && (text.charAt(index - 1) == '@' || index > 1 && text.charAt(index - 1) == '$' && text.charAt(index - 2) == '@');
                boolean raw = (language == LanguageId.GO||language==LanguageId.KOTLIN) && current == '`' || language == LanguageId.TOML && current == '\''
                    || (language == LanguageId.KOTLIN || language == LanguageId.SCALA || language == LanguageId.CSHARP) && length >= 3;
                boolean multiline = length >= 3 || verbatim || switch (language) {
                    case SQL, SHELL, RUBY, PERL, PHP, YAML, HTML, XML, RUST -> true;
                    case GO -> current == '`';
                    default -> false;
                };
                boolean sqlEscape=language==LanguageId.SQL&&current=='\''&&index>0&&(text.charAt(index-1)=='E'||text.charAt(index-1)=='e')
                    &&(index<2||!Character.isUnicodeIdentifierPart(text.charAt(index-2))&&text.charAt(index-2)!='$');
                scan.openQuote(delimiter.repeat(length), !raw && !verbatim && (language!=LanguageId.SQL||sqlEscape)
                    && !((language == LanguageId.SHELL || language == LanguageId.YAML) && current == '\''
                        && !(language == LanguageId.SHELL && index > 0 && text.charAt(index - 1) == '$'&&ShellHereDocuments.unescaped(text,index-1))),
                    verbatim || language == LanguageId.SQL || language == LanguageId.YAML && current == '\'', multiline, index + length);
                scan.mask(index, scan.index);
                scan.literal(index);
                continue;
            }
            if (ambiguousSlash && current == '/') {
                // Command arguments, division and slash literals need more
                // grammar in these languages. Do not invent a proven state.
                return null;
            }
            if(javascript&&current=='/'&&!scan.slashCertain)return null;
            if(javascript&&(current=='+'||current=='-')&&index+1<end&&text.charAt(index+1)==current) {
                scan.index+=2;scan.pendingControl=false;continue;
            }
            if (javascript && current == '/' && scan.regexAllowed) {
                int closing = regexEnd(text, index + 1, end);
                if (closing < 0) return null;
                scan.index = closing + 1;
                while (scan.index < end && Character.isLetter(text.charAt(scan.index))) scan.index++;
                scan.mask(index, scan.index);
                scan.literal(index);
                scan.regexAllowed = false;
                scan.slashCertain=true;
                scan.pendingControl = false;
                continue;
            }
            if (Character.isUnicodeIdentifierStart(current) || current == '$') {
                int finish = index + 1;
                while (finish < end && (Character.isUnicodeIdentifierPart(text.charAt(finish)) || text.charAt(finish) == '$')) finish++;
                String word = text.subSequence(index, finish).toString();
                boolean property = index > 0 && text.charAt(index - 1) == '.';
                if(javascript&&!property&&switch(word){case "of","await","yield","break","continue","debugger"->true;default->false;})
                    scan.slashCertain=false;
                else if(property)scan.slashCertain=true;
                scan.pendingControl = !property && (isControl(word) || word.equals("await") && scan.pendingControl);
                scan.regexAllowed = !property && switch (word) {
                    case "return", "throw", "case", "delete", "typeof", "void", "new", "yield", "await",
                        "in", "instanceof", "of", "else", "do" -> true;
                    default -> false;
                };
                scan.index = finish;
                if (inTemplate) scan.mask(index, finish);
                continue;
            }
            if (!Character.isWhitespace(current)) {
                // These tokens outside a recognized literal can carry syntax
                // this small lexer cannot prove (for example a continuation).
                if (current == '\\' || current == '`') scan.certainPrefix = false;
                if (current == '(') {
                    scan.slashCertain=true;
                    if (scan.parentheses != null && scan.parentheses.depth() >= MAX_NESTING) return null;
                    scan.parentheses = new Parenthesis(scan.pendingControl, scan.parentheses);
                    scan.regexAllowed = true;
                } else if (current == ')') {
                    scan.slashCertain=true;
                    scan.regexAllowed = scan.parentheses != null && scan.parentheses.control();
                    if (scan.parentheses != null) scan.parentheses = scan.parentheses.parent();
                } else if (inTemplate && current == '{') {
                    if (scan.template.braces() >= MAX_NESTING) return null;
                    scan.template = new Template(scan.template.braces() + 1, scan.template.parent());
                    scan.regexAllowed = true;
                } else if (inTemplate && current == '}') {
                    int braces = scan.template.braces() - 1;
                    scan.template = new Template(braces, scan.template.parent());
                    if (braces == 0) scan.kind = Kind.TEMPLATE;
                    else scan.slashCertain=false;
                    scan.regexAllowed = true;
                } else {
                    scan.slashCertain=!(javascript&&current=='}');
                    scan.regexAllowed = !Character.isLetterOrDigit(current) && current != ']' && current != '.';
                }
                scan.pendingControl = false;
            }
            scan.index++;
        }
        if(splice>=0) {
            boolean raw=language==LanguageId.CPP&&scan.kind==Kind.QUOTE&&!scan.escapes&&scan.close.startsWith(")");
            int slashes=0;for(int at=splice;at>=0&&text.charAt(at)=='\\';at--)slashes++;
            boolean quoted=scan.kind==Kind.QUOTE&&scan.escapes&&splice==end-1&&slashes%2!=0;
            boolean separatedCode=scan.kind==Kind.CODE&&splice>0&&Character.isWhitespace(text.charAt(splice-1));
            if(!raw&&!quoted&&!separatedCode)return null;
        }
        if(scan.kind==Kind.QUOTE&&!scan.multiline&&!cFamily&&language!=LanguageId.JAVASCRIPT&&language!=LanguageId.TYPESCRIPT
            &&language!=LanguageId.CSS&&language!=LanguageId.SCSS&&language!=LanguageId.GROOVY)scan.continuedQuote=false;
        return scan.result();
    }

    private static boolean sqlAlternativeQuote(CharSequence text, int at, int end) {
        int quote = at;
        if (text.charAt(quote) == 'n' || text.charAt(quote) == 'N') quote++;
        return quote + 1 < end && (text.charAt(quote) == 'q' || text.charAt(quote) == 'Q')
            && text.charAt(quote + 1) == '\'';
    }

    private static boolean starts(CharSequence text, int at, int end, String token) {
        if (at < 0 || token.length() > end - at) {
            return false;
        }
        for (int index = 0; index < token.length(); index++) {
            if (text.charAt(at + index) != token.charAt(index)) return false;
        }
        return true;
    }

    private static int cppRawDelimiterStart(CharSequence text, int at, int end) {
        if (at > 0 && (Character.isUnicodeIdentifierPart(Character.codePointBefore(text, at)) || text.charAt(at - 1) == '$')) {
            return -1;
        }
        if (starts(text, at, end, "R\"")) return at + 2;
        if (starts(text, at, end, "u8R\"")) return at + 4;
        if (starts(text, at, end, "uR\"") || starts(text, at, end, "UR\"") || starts(text, at, end, "LR\"")) {
            return at + 3;
        }
        return -1;
    }

    private static int leading(CharSequence text, int end) {
        int first = 0;
        while (first < end && (text.charAt(first) == ' ' || text.charAt(first) == '\t')) first++;
        return first;
    }

    private static boolean yamlBlockTail(CharSequence text, int from, int end) {
        for (int index = from; index < end; index++) {
            char current = text.charAt(index);
            if (current == '#') return index > from && Character.isWhitespace(text.charAt(index - 1));
            if (!Character.isWhitespace(current) && current != '+' && current != '-' && (current < '1' || current > '9')) return false;
        }
        return true;
    }

    private static int yamlBlockParentIndent(CharSequence text, int scalar) {
        int parent = leading(text, scalar);
        int node = parent;
        // Compact collections add indentation after their indicators without
        // adding leading whitespace: "- - description: |2" owns its scalar at
        // the mapping key's column, while "- - |2" uses the inner dash's column.
        while (node + 1 < scalar) {
            char indicator = text.charAt(node);
            if ((indicator != '-' && indicator != '?' && indicator != ':')
                || !Character.isWhitespace(text.charAt(node + 1))) break;
            parent = node++;
            while (node < scalar && Character.isWhitespace(text.charAt(node))) node++;
        }
        int content = node;
        // Node properties do not turn a direct sequence scalar into a mapping.
        while (content < scalar && (text.charAt(content) == '&' || text.charAt(content) == '!')) {
            while (content < scalar && !Character.isWhitespace(text.charAt(content))) content++;
            while (content < scalar && Character.isWhitespace(text.charAt(content))) content++;
        }
        return content < scalar ? node : parent;
    }

    private static boolean yamlScalarStart(CharSequence text, int at) {
        while (true) {
            int previous = at - 1;
            while (previous >= 0 && Character.isWhitespace(text.charAt(previous))) previous--;
            if (previous < 0) return true;
            char before = text.charAt(previous);
            // Quote and block-scalar indicators inside a plain scalar are text.
            // A new scalar starts at a node boundary, including flow collections.
            if (before == ':') {
                return previous + 1 < at || previous > 0
                    && (text.charAt(previous - 1) == '\'' || text.charAt(previous - 1) == '"');
            }
            if (before == '[' || before == '{' || before == ',') return true;
            if ((before == '-' || before == '?') && previous + 1 < at) {
                at = previous;
            } else {
                if (previous + 1 == at) return false;
                int token = previous;
                while (token > 0 && !Character.isWhitespace(text.charAt(token - 1))) token--;
                if (text.charAt(token) == '!' || text.charAt(token) == '&') {
                    at = token;
                } else {
                    return false;
                }
            }
        }
    }

    private static boolean isControl(String word) {
        return switch (word) {
            case "if", "while", "for", "with", "switch", "catch" -> true;
            default -> false;
        };
    }

    private static int regexEnd(CharSequence text, int from, int end) {
        boolean characterClass = false;
        for (int index = from; index < end; index++) {
            char current = text.charAt(index);
            if (current == '\\') index++;
            else if (current == '[') characterClass = true;
            else if (current == ']') characterClass = false;
            else if (current == '/' && !characterClass) return index;
        }
        return -1;
    }

    private static final class Scan {
        private final char[] code;
        private Kind kind;
        private String close;
        private boolean escapes;
        private boolean doubled;
        private boolean multiline;
        private int depth;
        private int indent;
        private Template template;
        private Parenthesis parentheses;
        private boolean regexAllowed;
        private boolean pendingControl;
        private boolean continuedQuote;
        private boolean certainPrefix;
        private boolean slashCertain;
        private ShellHereDocuments.State heredocs;
        private int index;

        private Scan(CharSequence text, int end, boolean produceCode, State before) {
            code = produceCode ? new char[end] : null;
            if (code != null) {
                for (int offset = 0; offset < end; offset++) code[offset] = text.charAt(offset);
            }
            kind = before.kind();
            close = before.close();
            escapes = before.escapes();
            doubled = before.doubled();
            multiline = before.multiline();
            depth = before.depth();
            indent = before.indent();
            template = before.template();
            parentheses = before.parentheses();
            regexAllowed = before.regexAllowed();
            pendingControl = before.pendingControl();
            certainPrefix = before.certainPrefix();
            slashCertain=before.slashCertain();
            heredocs = before.heredocs();
        }

        private void openQuote(String delimiter, boolean escape, boolean doubleDelimiter, boolean multipleLines, int afterOpening) {
            kind = Kind.QUOTE;
            close = delimiter;
            escapes = escape;
            doubled = doubleDelimiter;
            multiline = multipleLines;
            index = afterOpening;
        }

        private void mask(int from, int to) {
            if (code != null) Arrays.fill(code, from, to, ' ');
        }

        private void literal(int opening) {
            if (code != null && template == null) code[opening] = '0';
        }

        private Result result() {
            boolean atCode = kind == Kind.CODE && template == null;
            Kind after = kind == Kind.QUOTE && !multiline && !continuedQuote ? Kind.CODE : kind;
            // An ordinary string left open at a newline may require recovery
            // or continuation grammar. Keep useful masking/indent increases,
            // but preserve the conservative guard against deleting indentation.
            boolean certain = certainPrefix && !(kind == Kind.QUOTE && !multiline);
            State state = new State(after, close, escapes, doubled, multiline, depth, indent, template,
                parentheses, regexAllowed, pendingControl, certain, heredocs,null,slashCertain);
            return new Result(state, atCode, code == null ? null : new String(code));
        }
    }
}
