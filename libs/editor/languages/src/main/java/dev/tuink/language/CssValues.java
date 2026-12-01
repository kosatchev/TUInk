package dev.tuink.language;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.regex.Pattern;

/** Custom properties and Sass variables can carry data whose interior whitespace is observable. */
final class CssValues {
    private static final Pattern CUSTOM=Pattern.compile("(?:^|[;{}])\\s*(--[\\p{L}\\p{N}_\\-\\x{80}-\\x{ffff}]*)\\s*:");
    private static final Pattern SASS=Pattern.compile("(?:^|[;{}])\\s*(?:--[\\p{L}\\p{N}_\\-\\x{80}-\\x{ffff}]*|\\$[\\p{L}\\p{N}_-]+)\\s*:");
    private static final Pattern CUSTOM_NAME=Pattern.compile("(?:^|[;{}])\\s*--[\\p{L}\\p{N}_\\-\\x{80}-\\x{ffff}]*\\s*$");
    private static final Pattern SASS_NAME=Pattern.compile("(?:^|[;{}])\\s*(?:--[\\p{L}\\p{N}_\\-\\x{80}-\\x{ffff}]*|\\$[\\p{L}\\p{N}_-]+)\\s*$");
    private final boolean sass;
    private final ArrayDeque<Character> closing=new ArrayDeque<>();
    private boolean value;
    private boolean pendingName;
    CssValues(boolean sass){this.sass=sass;}
    CssValues(CssValues source){sass=source.sass;closing.addAll(source.closing);value=source.value;pendingName=source.pendingName;}
    boolean read(String code,int row)throws IOException {
        boolean preserve=value;int at=0;
        if(pendingName) {
            while(at<code.length()&&Character.isWhitespace(code.charAt(at)))at++;
            if(at==code.length())return false;
            pendingName=false;
            if(code.charAt(at)==':'){value=true;at++;}
        }
        while(at<code.length()) {
            if(!value) {
                var match=(sass?SASS:CUSTOM).matcher(code);
                if(!match.find(at)){pendingName=(sass?SASS_NAME:CUSTOM_NAME).matcher(code).find(at);break;}
                at=match.end();value=true;
            } else {
                char c=code.charAt(at++);
                if(c=='('||c=='['||c=='{') {
                    if(closing.size()>=128)throw new IOException("CSS value nesting exceeds 128 on line "+(row+1));
                    closing.push(c=='('?')':c=='['?']':'}');
                } else if(c==')'||c==']'||c=='}') {
                    if(closing.isEmpty()) {
                        if(c!='}')throw new IOException("Unmatched CSS value delimiter on line "+(row+1));
                        value=false;at--;
                    } else if(closing.pop()!=c)throw new IOException("Mismatched CSS value delimiter on line "+(row+1));
                } else if(c==';'&&closing.isEmpty()){value=false;at--;}
            }
        }
        return preserve;
    }
}
