package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.core.DocumentEditLimitException;
import dev.tuink.core.SearchException;
import dev.tuink.editor.backend.PreparedDocumentEdit;
import dev.tuink.editor.command.DocumentCommandTarget;
import dev.tuink.editor.storage.StorageOperation;
import java.io.IOException;
import org.junit.jupiter.api.Test;

class SearchPreparedOutcomeTest {
    @Test void aDetachedReplacementRefusalPreservesTheDomainMessageWithoutAnAdmissibleReceipt() throws Exception {
        var failure = new DocumentEditLimitException();
        var result = SearchCommandHandler.performPrepared(prepared(operation -> { throw failure; }), operation());
        assertEquals(failure.getMessage(), result.refusal());
        assertNull(result.completion());
        var complex = new SearchException("Owned query refusal", "Search refused") {};
        result = SearchCommandHandler.performPrepared(prepared(operation -> { throw complex; }), operation());
        assertEquals(complex.getMessage(), result.refusal());
    }

    @Test void providerFailuresAndCancellationKeepTheirOriginalFailureChannels() {
        IOException io = new IOException("owned provider failure");
        assertSame(io, assertThrows(IOException.class,
            () -> SearchCommandHandler.performPrepared(prepared(operation -> { throw io; }), operation())));
        var cancelled = operation();
        cancelled.requestCancellation();
        assertThrows(IOException.class, () -> SearchCommandHandler.performPrepared(
            prepared(operation -> { fail("Cancelled preparation called its provider"); return null; }), cancelled));
    }

    private static StorageOperation operation() { return new StorageOperation(StorageOperation.Phase.STAGING); }

    private static PreparedDocumentEdit prepared(Action action) {
        return new PreparedDocumentEdit() {
            @Override public DocumentCommandTarget target() { return null; }
            @Override public Completion perform(StorageOperation operation) throws IOException { return action.perform(operation); }
        };
    }

    @FunctionalInterface private interface Action {
        PreparedDocumentEdit.Completion perform(StorageOperation operation) throws IOException;
    }
}
