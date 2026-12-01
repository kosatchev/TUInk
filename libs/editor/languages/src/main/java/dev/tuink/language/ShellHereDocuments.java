package dev.tuink.language;

import java.util.ArrayList;
import java.util.List;

/** Bounded shell redirection recognition shared by lexical and indentation consumers. */
public final class ShellHereDocuments {
    private ShellHereDocuments() {}
    public record Delimiter(String text, boolean stripTabs, boolean quoted) {}
    /** A substitution suspends its caller's redirections and lexical context until its own body finishes. */
    public record Command(char quote, int parentheses, boolean backtick, List<Delimiter> pending,
                          int arithmetic, boolean conditional) {
        public Command { pending = List.copyOf(pending); }
        Command nested(int depth) { return new Command(quote, depth, backtick, pending, arithmetic, conditional); }
        int weight() { return pending.stream().mapToInt(d -> d.text().length() + 1).sum() + 1; }
    }
    public record State(List<Delimiter> pending, boolean reading, char quote, int arithmetic, String joined, List<Command> commands,
                        boolean ansi,boolean word,boolean continued,boolean conditional) {
        public State(List<Delimiter> pending,boolean reading,char quote,int arithmetic,String joined,List<Command> commands){this(pending,reading,quote,arithmetic,joined,commands,false,false,false,false);}
        public static final State EMPTY = new State(List.of(), false, '\0', 0, "", List.of());
        public State { pending = List.copyOf(pending); commands = List.copyOf(commands); }
        public int weight() { return pending.stream().mapToInt(d -> d.text().length() + 1).sum()
            + joined.length() + commands.stream().mapToInt(Command::weight).sum() + 1; }
    }
    public record Result(State state, boolean body, String problem,int commentAt) {
        public Result(State state,boolean body,String problem){this(state,body,problem,-1);}
    }

    public static Result scan(CharSequence text, State previous) {
        return scan(text, previous, true);
    }

    /** Painting may recover partial syntax; its result must never authorize a text transformation. */
    public static Result scanForDisplay(CharSequence text, State previous) {
        return scan(text, previous, false);
    }

    private static Result scan(CharSequence text, State previous, boolean strict) {
        State state = previous == null ? State.EMPTY : previous;
        String line = text.toString();
        if (state.reading() && !state.pending().isEmpty()) return body(line, state);
        var pending = new ArrayList<>(state.pending());
        var commands = new ArrayList<>(state.commands());
        char quote = state.quote();
        int arithmetic = state.arithmetic();
        boolean continued = false,ansi=state.ansi(),word=state.continued()&&state.word(),conditional=state.conditional();int commentAt=-1;
        for (int index = 0; index < line.length(); index++) {
            char character = line.charAt(index);
            if (character == '\\' && (quote != '\''||ansi)) {
                continued = index + 1 == line.length();
                if(!continued)word=true;
                index++;
                continue;
            }
            if (quote != '\'' && line.startsWith("${", index)) {
                int end = ShellParameterExpansion.end(line, index, line.length());
                if (end < 0 && strict) return new Result(state, false, "Complex or multiline Shell parameter expansion needs a specialized parser");
                if (end >= 0) { index = end - 1; word = true; continue; }
            }
            boolean substitution = quote != '\'' && line.startsWith("$(", index) && !line.startsWith("$((", index);
            boolean process = quote == '\0' && arithmetic == 0 && (line.startsWith("<(", index) || line.startsWith(">(", index));
            if (substitution || process) {
                if (commands.size() >= 128) return new Result(state, false, "Shell substitution nesting exceeds 128");
                commands.add(new Command(quote, 1, false, pending, arithmetic, conditional));
                pending = new ArrayList<>(); quote = '\0'; arithmetic = 0; conditional = false;
                word=false;index++; continue;
            }
            if (quote != '\'' && character == '`') {
                if (!commands.isEmpty() && commands.get(commands.size() - 1).backtick()) {
                    if (!pending.isEmpty()) return new Result(state, false, "Heredoc must finish before its substitution closes");
                    var command = commands.remove(commands.size() - 1);
                    quote = command.quote(); pending = new ArrayList<>(command.pending());
                    arithmetic = command.arithmetic(); conditional = command.conditional();
                    word=true;
                } else {
                    if (commands.size() >= 128) return new Result(state, false, "Shell substitution nesting exceeds 128");
                    commands.add(new Command(quote, 0, true, pending, arithmetic, conditional));
                    pending = new ArrayList<>(); quote = '\0'; arithmetic = 0; conditional = false; word=false;
                }
                continue;
            }
            if (quote != '\0') {
                if (character == quote) {quote = '\0';ansi=false;word=true;}
                continue;
            }
            if (strict && !commands.isEmpty() && !word && line.startsWith("case", index)
                && (index + 4 == line.length() || " \t;|&<>()".indexOf(line.charAt(index + 4)) >= 0))
                return new Result(state, false, "Shell case patterns inside substitutions need a specialized parser");
            if (character == '\'' || character == '"') { quote = character;ansi=character=='\''&&index>0&&line.charAt(index-1)=='$'&&unescaped(line,index-1);word=true;continue; }
            if(!word&&line.startsWith("[[",index)){conditional=true;index++;continue;}
            if(conditional&&!word&&line.startsWith("]]",index)){conditional=false;word=true;index++;continue;}
            if (character == '#' && !word) {commentAt=index;break;}
            if(character==' '||character=='\t'||!conditional&&";|&<>()".indexOf(character)>=0)word=false;
            else word=true;
            if (line.startsWith("$((", index)) { arithmetic += 2; index += 2; continue; }
            if (line.startsWith("((", index) && arithmetic == 0) { arithmetic = 2; index++; continue; }
            if (arithmetic > 0) {
                if (character == '(') arithmetic++;
                if (character == ')') arithmetic--;
                continue;
            }
            if (!conditional&&!commands.isEmpty() && !commands.get(commands.size() - 1).backtick() && (character == '(' || character == ')')) {
                var command = commands.get(commands.size() - 1);
                int depth = command.parentheses() + (character == '(' ? 1 : -1);
                if (depth == 0) {
                    if (!pending.isEmpty()) return new Result(state, false, "Heredoc must finish before its substitution closes");
                    commands.remove(commands.size() - 1);
                    quote = command.quote(); pending = new ArrayList<>(command.pending());
                    arithmetic = command.arithmetic(); conditional = command.conditional(); word=true;
                } else commands.set(commands.size() - 1, command.nested(depth));
                continue;
            }
            if (line.startsWith("<<<", index)) { index += 2; continue; }
            if (!line.startsWith("<<", index)) continue;
            boolean stripTabs = index + 2 < line.length() && line.charAt(index + 2) == '-';
            index += stripTabs ? 3 : 2;
            while (index < line.length() && (line.charAt(index) == ' ' || line.charAt(index) == '\t')) index++;
            var delimiter = ShellHereDocumentWord.read(line, index);
            if (delimiter == null) return new Result(state, false, "Incomplete or unsupported heredoc delimiter");
            if (pending.size() + commands.stream().mapToInt(c -> c.pending().size()).sum() >= 128)
                return new Result(state, false, "Too many pending heredocs");
            pending.add(new Delimiter(delimiter.text(), stripTabs, delimiter.quoted()));
            index = delimiter.end() - 1;
        }
        return new Result(new State(pending, !continued && quote == '\0' && !pending.isEmpty(), quote, arithmetic, "", commands,ansi,continued&&word,continued,conditional), false, "",commentAt);
    }

    static boolean unescaped(CharSequence text,int at){int slashes=0;while(at>0&&text.charAt(--at)=='\\')slashes++;return slashes%2==0;}

    private static Result body(String line, State state) {
        var delimiter = state.pending().get(0);
        int start = 0;
        if (delimiter.stripTabs()) while (start < line.length() && line.charAt(start) == '\t') start++;
        String candidate = line.substring(start);
        boolean continued = false;
        if (!delimiter.quoted()) {
            int slashes = 0;
            for (int index = candidate.length() - 1; index >= 0 && candidate.charAt(index) == '\\'; index--) slashes++;
            continued = slashes % 2 != 0;
            if (continued) candidate = candidate.substring(0, candidate.length() - 1);
        }
        String joined = state.joined();
        // A prefix longer than the marker cannot become the marker after joining.
        if (joined.length() + candidate.length() > delimiter.text().length()) candidate = "\0";
        else candidate = joined + candidate;
        List<Delimiter> pending = state.pending();
        if (!continued && candidate.equals(delimiter.text())) pending = pending.subList(1, pending.size());
        return new Result(new State(pending, !pending.isEmpty(), state.quote(), state.arithmetic(),
            continued ? candidate : "", state.commands(), state.ansi(), state.word(), state.continued(), state.conditional()), true, "");
    }
}
