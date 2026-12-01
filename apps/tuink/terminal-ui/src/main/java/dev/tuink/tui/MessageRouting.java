package dev.tuink.tui;

import java.util.function.Consumer;

/** One delivery per outcome, addressed to its captured owner rather than the currently focused dialog. */
final class MessageRouting {
    private MessageRouting() {}
    static void deliver(String message, boolean ownerVisible, Consumer<String> owner, Consumer<String> fallback) {
        String text = message == null || message.isBlank() ? "Operation failed" : message;
        if (ownerVisible) owner.accept(text);
        else fallback.accept(text);
    }
}
