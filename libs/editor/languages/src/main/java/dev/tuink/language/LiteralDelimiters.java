package dev.tuink.language;

/** Bounded literal opener recognition used by editing and presentation scanners. */
public final class LiteralDelimiters {
    private LiteralDelimiters() {}
    public record RustRawString(int quote, int hashes) {}

    /** All three Rust raw literal families use the same quote/hash delimiter grammar. */
    public static RustRawString rustRaw(CharSequence text, int index, int end) {
        if (index < 0 || index >= end || end > text.length()
            || index > 0 && Character.isUnicodeIdentifierPart(Character.codePointBefore(text, index))) return null;
        char first = text.charAt(index);
        int quote;
        if (first == 'r') quote = index + 1;
        else if ((first == 'b' || first == 'c') && index + 1 < end && text.charAt(index + 1) == 'r') quote = index + 2;
        else return null;
        int hashes = 0;
        while (quote < end && text.charAt(quote) == '#') {
            if (++hashes > 255) return null;
            quote++;
        }
        return quote < end && text.charAt(quote) == '"' ? new RustRawString(quote, hashes) : null;
    }

    public static String sqlDollar(CharSequence text, int index, int end) {
        if (!sqlDollarStart(text,index,end)) return null;
        int tail = index + 1;
        while (tail < end && tail - index <= 128
            && sqlIdentifier(text.charAt(tail)) && text.charAt(tail)!='$') tail++;
        return tail < end && text.charAt(tail) == '$' && tail - index <= 128
            && (tail == index + 1 || !Character.isDigit(text.charAt(index + 1)))
            ? text.subSequence(index, tail + 1).toString() : null;
    }

    static boolean sqlDollarStart(CharSequence text,int at,int end) {
        if(text.charAt(at)!='$'||at>0&&sqlIdentifier(text.charAt(at-1))||at+1>=end)return false;
        char next=text.charAt(at+1);return next=='$'||next=='_'||Character.isLetter(next)||next>=128;
    }
    private static boolean sqlIdentifier(char c){return c=='$'||c=='_'||Character.isLetterOrDigit(c)||c>=128;}

    /** Unicode translation happens before Java comments and quotes, including inside comments. */
    static boolean javaSyntaxEscape(CharSequence text,int end) {
        int slashes=0;
        for(int at=0;at<end;at++) {
            char c=text.charAt(at);
            if(c!='\\'){slashes=0;continue;}
            boolean eligible=(slashes++&1)==0;
            if(!eligible||at+1>=end||text.charAt(at+1)!='u')continue;
            int digits=at+1;while(digits<end&&text.charAt(digits)=='u')digits++;
            if(digits+4>end)return true;
            int value=0;for(int i=0;i<4;i++){int digit=Character.digit(text.charAt(digits+i),16);if(digit<0)return true;value=value*16+digit;}
            // Identifier/ordinary string characters cannot create a new literal boundary.
            // Syntax, whitespace and translated backslashes need a translated source map.
            if(!Character.isJavaIdentifierPart((char)value))return true;
            at=digits+3;slashes=0;
        }
        return false;
    }

    static int cSplice(CharSequence text,int end) {
        int tail=end;while(tail>0&&Character.isWhitespace(text.charAt(tail-1)))tail--;
        return tail>0&&text.charAt(tail-1)=='\\'?tail-1:-1;
    }
    static boolean cTrigraph(CharSequence text,int end) {
        return cTrigraph(text,0,end);
    }
    static boolean cTrigraph(CharSequence text,int start,int end) {
        for(int i=start;i+2<end;i++)if(text.charAt(i)=='?'&&text.charAt(i+1)=='?'&&"()/<>='!-".indexOf(text.charAt(i+2))>=0)return true;
        return false;
    }
}
