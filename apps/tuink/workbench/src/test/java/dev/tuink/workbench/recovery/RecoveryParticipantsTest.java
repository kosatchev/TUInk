package dev.tuink.workbench.recovery;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.session.recovery.PreparedCheckpoint;
import dev.tuink.editor.session.recovery.RecoveryParticipant;
import org.junit.jupiter.api.Test;

class RecoveryParticipantsTest {
    private record Source(DocumentId documentId, Status status, String checkpoint) implements RecoveryParticipant<String> {
        @Override public PreparedCheckpoint<String> prepareCheckpoint() { return () -> checkpoint; }
    }
    @Test void liveToFrozenHandoffKeepsEntryIdentityAndAdvancesTheRevisionAcrossDifferentCounters() throws Exception {
        var participants = new RecoveryParticipants<String>();
        var document = new DocumentId("shared"); var liveOwner = new Object(); var frozenOwner = new Object();
        var live = participants.bind(liveOwner, new Source(document, new RecoveryParticipant.Status(true, 90), "live"));
        long before = live.status().revision();
        var same = participants.bind(liveOwner, new Source(document, new RecoveryParticipant.Status(true, 90), "other view"));
        assertSame(live, same); assertEquals(before, same.status().revision());
        var frozen = participants.bind(frozenOwner, new Source(document, new RecoveryParticipant.Status(true, 0), "frozen"));
        assertSame(live, frozen); assertTrue(frozen.status().revision() > before);
        assertEquals("frozen", frozen.prepareCheckpoint().materialize());
        long dirty = frozen.status().revision();
        participants.bind(frozenOwner, new Source(document, new RecoveryParticipant.Status(false, 0), "saved"));
        assertFalse(frozen.status().dirty()); assertTrue(frozen.status().revision() > dirty);
    }
}
