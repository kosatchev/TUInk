package dev.tuink.language;

import dev.tuink.editor.language.LanguageId;
import dev.tuink.editor.language.LanguageModule.*;
import java.io.IOException;
import java.util.Locale;
import java.util.ArrayDeque;
import java.util.List;
import java.util.regex.Pattern;

/** The outer language owns embedded data boundaries and leaves their bytes intact. */
final class EmbeddedIndentation implements IndentationScan {
    private static final Pattern RAW = Pattern.compile("<(script|style|pre|textarea)(?:\\s|>|$)", Pattern.CASE_INSENSITIVE);
    private final LanguageIndentation outer;
    private final LanguageId language;
    private ShellHereDocuments.State shell = ShellHereDocuments.State.EMPTY;
    private Pattern close;
    private boolean continuation;
    private char escape = '\\';
    private record Instruction(String text,Instruction previous,int weight) {}
    private Instruction instruction;
    private boolean directives=true;
    private static final Pattern DIRECTIVE=Pattern.compile("#\\s*(escape|syntax|check)\\s*=\\s*(.*?)\\s*",Pattern.CASE_INSENSITIVE);

    EmbeddedIndentation(String name, LanguageId language) {
        this.language = language;
        outer = new LanguageIndentation(name, language);
    }

    private EmbeddedIndentation(EmbeddedIndentation source) {
        outer = source.outer.copy(); language = source.language; shell = source.shell;
        close = source.close; continuation = source.continuation; escape = source.escape;directives=source.directives;instruction=source.instruction;
    }
    @Override public IndentationScan copy() { return new EmbeddedIndentation(this); }

    @Override public LineIndent read(CharSequence text, int indent, long before, long after, int row) throws IOException {
        if (text.length() > 65_536) throw new IOException("Embedded indentation analysis limit on line " + (row + 1));
        if (language == LanguageId.DOCKERFILE) {
            // Docker matches physical heredoc terminators; Bash backslash joining does not apply.
            if(shell.reading()) {
                var delimiter=shell.pending().get(0);int start=0;
                if(delimiter.stripTabs())while(start<text.length()&&text.charAt(start)=='\t')start++;
                if(text.subSequence(start,text.length()).toString().equals(delimiter.text())) {
                    var remaining=shell.pending().subList(1,shell.pending().size());
                    shell=new ShellHereDocuments.State(remaining,!remaining.isEmpty(),'\0',0,"",List.of());
                }
                return new LineIndent(true,true,false,null);
            }
            String line=text.toString();
            String content=(row==0&&line.startsWith("\uFEFF")?line.substring(1):line).stripLeading();
            if(!shell.reading()&&directives) {
                var directive=DIRECTIVE.matcher(content);
                if(directive.matches()) {
                    if(directive.group(1).equalsIgnoreCase("syntax")&&!directive.group(2).matches("(?:docker\\.io/)?docker/dockerfile(?::[A-Za-z0-9._-]+|@sha256:[0-9a-f]{64})?"))
                        throw new IOException("Custom Dockerfile frontend needs its own indentation parser on line "+(row+1));
                    if(directive.group(1).equalsIgnoreCase("escape")) {
                        String value=directive.group(2);if(!value.equals("\\")&&!value.equals("`"))throw new IOException("Unsupported Dockerfile escape directive on line "+(row+1));
                        escape=value.charAt(0);
                    }
                } else directives=false;
            }
            boolean wasContinuation = continuation;
            // Docker removes comment/empty lines before joining instruction arguments.
            if(!shell.reading()&&(content.isEmpty()||content.startsWith("#")))return new LineIndent(true,true,false,null);
            int tail=line.length();while(tail>0&&(line.charAt(tail-1)==' '||line.charAt(tail-1)=='\t'))tail--;
            continuation=tail>0&&line.charAt(tail-1)==escape&&(tail<2||line.charAt(tail-2)!=escape);
            String fragment=continuation?line.substring(0,tail-1):line;
            int weight=(instruction==null?0:instruction.weight())+fragment.length()+1;
            if(weight>65_536)throw new IOException("Dockerfile instruction analysis exceeds 65536 units on line "+(row+1));
            instruction=new Instruction(fragment,instruction,weight);
            if(!continuation) {
                var parts=new ArrayDeque<String>();for(var part=instruction;part!=null;part=part.previous())parts.addFirst(part.text());
                String logical=String.join("",parts);instruction=null;
                if(logical.contains("<<")&&(logical.contains("#")||logical.indexOf('`')>=0||logical.contains("$(")))
                    throw new IOException("Ambiguous Dockerfile heredoc header needs a specialized parser on line "+(row+1));
                var result=ShellHereDocuments.scan(logical,ShellHereDocuments.State.EMPTY);
                if(!result.problem().isEmpty())throw new IOException(result.problem()+" on line "+(row+1));
                if(result.state().quote()!='\0'||!result.state().commands().isEmpty())
                    throw new IOException("Unclosed Dockerfile command quote on line "+(row+1));
                shell=result.state();
            }
            if (wasContinuation) return new LineIndent(true, true, false, null);
            // Docker removes continuation escapes before parsing command arguments.
            // Only the instruction's leading prefix is editable; its argument lines stay raw.
            return new LineIndent(indent==text.length(),false,indent<text.length(),null);
        } else {
            String line = text.toString().toLowerCase(Locale.ROOT);
            if (close != null) {
                if (close.matcher(line).find()) close = null;
                return new LineIndent(true, true, false, null);
            }
            var raw = RAW.matcher(line);
            if (raw.find()) {
                Pattern closing = Pattern.compile("</" + raw.group(1) + "(?:\\s|/?>)");
                if (!closing.matcher(line).find(raw.end())) close = closing;
            } else if (line.contains("<![cdata[") && !line.contains("]]>")) {
                close = Pattern.compile("\\]\\]>");
            }
            // Text nodes may contain significant whitespace even outside a pre element.
            if (indent < text.length() && text.charAt(indent) != '<') return new LineIndent(true, true, false, null);
        }
        return outer.read(text, indent, before, after, row);
    }

    @Override public void finish() throws IOException {
        outer.finish();
        if (!shell.pending().isEmpty()) throw new IOException("Unclosed Dockerfile heredoc " + shell.pending().get(0).text());
        if(continuation)throw new IOException("Unclosed Dockerfile instruction continuation");
    }
}
