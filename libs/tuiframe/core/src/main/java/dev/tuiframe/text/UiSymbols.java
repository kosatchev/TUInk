package dev.tuiframe.text;

import java.util.Objects;
import java.util.function.Supplier;

/** Symbol profile for application-owned terminal decorations. */
public enum UiSymbols {
    UNICODE, ASCII;

    private static final ThreadLocal<Supplier<UiSymbols>> ACTIVE = new ThreadLocal<>();

    public static UiSymbols current() {
        var profile = ACTIVE.get();
        return profile == null ? UNICODE : profile.get();
    }

    /** Bind the profile of one UI owner. Workers bind the captured profile of their request. */
    public static Scope use(Supplier<UiSymbols> profile) {
        var previous = ACTIVE.get();
        ACTIVE.set(Objects.requireNonNull(profile));
        return () -> {
            if (previous == null) ACTIVE.remove();
            else ACTIVE.set(previous);
        };
    }

    @FunctionalInterface
    public interface Scope extends AutoCloseable {
        @Override void close();
    }

    public static String tree(boolean expanded) { return cell(expanded ? '▾' : '▸'); }
    public static String control(boolean expanded) { return cell(expanded ? '▼' : '▶'); }

    /** Single-cell decorations retain their width across profiles. */
    public static String cell(char unicode) { return String.valueOf(current().character(unicode)); }

    public char character(char unicode) {
        if (this == UNICODE) return unicode;
        return switch (unicode) {
            case '─', '━', '═', '╴', '╶', '╌', '┄', '┈', '−', '–', '—' -> '-';
            case '│', '┃', '║', '┊', '┆', '▏' -> '|';
            case '┌', '┐', '└', '┘', '├', '┤', '┬', '┴', '┼', '╭', '╮', '╰', '╯', '╪' -> '+';
            case '╱' -> '/';
            case '╲' -> '\\';
            case '▸' -> '+';
            case '▾' -> '-';
            case '▶', '›', '»', '→' -> '>';
            case '◀', '‹', '←' -> '<';
            case '▼', '↓' -> 'v';
            case '▲', '↑' -> '^';
            case '█', '◆' -> '#';
            case '▒', '░', '·', '…' -> '.';
            case '●', '•' -> '*';
            case '◇', '○' -> 'o';
            case '★' -> '@';
            case '✓' -> 'x';
            case '⋮' -> ':';
            case '∅' -> '-';
            case '�' -> '?';
            default -> unicode;
        };
    }

    /** Apply to a generated label or decoration before it is measured. */
    public static String label(String text) { return current().render(text, false); }

    /** Apply to generated graphics whose positions are already measured in cells. */
    public static String drawing(String text) { return current().render(text, true); }

    private String render(String text, boolean fixedWidth) {
        if (this == UNICODE) return text;
        var result = new StringBuilder(text.length());
        for (int i = 0; i < text.length(); i++) {
            char glyph = text.charAt(i);
            if (fixedWidth) result.append(character(glyph));
            else switch (glyph) {
                case '…' -> result.append("...");
                case '→' -> result.append("->");
                case '←' -> result.append("<-");
                case '·' -> result.append('/');
                default -> result.append(character(glyph));
            }
        }
        return result.toString();
    }
}
