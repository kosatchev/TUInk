package dev.tuiframe.jline;

import java.util.Locale;
import java.util.function.Consumer;

/** Session-scoped keyboard modes. Never waits for a reply on the input/render thread. */
final class TerminalKeyboard {
    private static final String CSI = "\u001b[";
    private enum State { LEGACY, PROBING, KITTY, XTERM, CLOSED }

    private final Consumer<String> write;
    private State state = State.LEGACY;
    private String previousXterm;
    private boolean queried;

    TerminalKeyboard(Consumer<String> write) { this.write = write; }

    synchronized void start(String preference, String term) {
        switch (preference.toLowerCase(Locale.ROOT)) {
            case "legacy" -> { return; }
            case "kitty" -> pushKitty();
            case "xterm" -> enableXterm();
            case "auto" -> {
                if (term != null && !"linux".equals(term) && !term.startsWith("vt100")) {
                    queried = true;
                    state = State.PROBING;
                    // Request Kitty flags, modifyOtherKeys and a primary DA reply as an ordering fence.
                    write.accept(CSI + "?u" + CSI + "?4m" + CSI + "c");
                }
            }
            default -> { /* Unknown preferences leave legacy input intact. */ }
        }
    }

    /** Consume only protocol replies, including duplicates arriving after negotiation. */
    synchronized boolean reply(String sequence) {
        if (!queried || sequence.isEmpty()) return false;
        if (sequence.startsWith("?") && sequence.endsWith("u") && sequence.matches("\\?[0-9]{1,5}u")) {
            if (state == State.PROBING) pushKitty();
            return true;
        }
        if (sequence.startsWith(">4;") && sequence.matches(">4;[012]m")) {
            if (state == State.PROBING) previousXterm = sequence;
            return true;
        }
        if (sequence.startsWith("?") && sequence.endsWith("c") && sequence.matches("\\?[0-9;]+c")) {
            if (state == State.PROBING) {
                if (">4;0m".equals(previousXterm)) enableXterm();
                else state = State.LEGACY; // Preserve enabled and unreported modes, including old tmux panes.
            }
            return true;
        }
        return false;
    }

    private void pushKitty() {
        state = State.KITTY;
        write.accept(CSI + ">1u"); // Disambiguate only. No releases, associated text or alternate key fields.
    }

    private void enableXterm() {
        state = State.XTERM;
        write.accept(CSI + ">4;1m");
    }

    synchronized boolean kitty() { return state == State.KITTY; }

    synchronized String restore() {
        String sequence = switch (state) {
            case KITTY -> CSI + "<u";
            case XTERM -> CSI + (previousXterm == null ? ">4m" : previousXterm);
            default -> "";
        };
        state = State.CLOSED;
        return sequence;
    }
}
