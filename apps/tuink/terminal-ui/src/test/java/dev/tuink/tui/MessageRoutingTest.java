package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import java.util.ArrayList;
import org.junit.jupiter.api.Test;

class MessageRoutingTest {
    @Test void aVisibleOwnerReceivesTheErrorWithoutAnEditorNotification() {
        var local = new ArrayList<String>(); var global = new ArrayList<String>();
        MessageRouting.deliver("Cannot write", true, local::add, global::add);
        assertEquals(java.util.List.of("Cannot write"), local);
        assertTrue(global.isEmpty());
    }
    @Test void anUnavailableOwnerUsesTheFallbackExactlyOnce() {
        var local = new ArrayList<String>(); var global = new ArrayList<String>();
        MessageRouting.deliver("Cannot write file.txt", false, local::add, global::add);
        assertTrue(local.isEmpty()); assertEquals(1, global.size());
    }
    @Test void identicalTextFromDifferentOperationsIsNotSuppressed() {
        var messages = new ArrayList<String>();
        MessageRouting.deliver("Permission denied", false, ignored -> fail(), messages::add);
        MessageRouting.deliver("Permission denied", false, ignored -> fail(), messages::add);
        assertEquals(2, messages.size());
    }
}
