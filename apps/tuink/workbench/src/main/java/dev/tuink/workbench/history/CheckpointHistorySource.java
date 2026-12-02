package dev.tuink.workbench.history;

import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.storage.DocumentCheckpoints;

/** Adapts document-owned immutable pins without changing their lifetime or copying text. */
public final class CheckpointHistorySource {
    private CheckpointHistorySource() {}
    private static FileVersion.Key key(DocumentId owner, long id) {
        return id == 0 ? null : new FileVersion.Key(FileVersion.Origin.LOCAL, owner.value(), "L" + id);
    }
    public static FileVersion version(DocumentId owner, DocumentCheckpoints.Entry entry) {
        return FileVersion.captured(key(owner, entry.id()), "[LOCAL] " + entry.label(), entry.createdAt(),
            new FileVersion.Content(entry.text(), entry.metadata(), entry.fingerprint()),
            key(owner, entry.previousId()), key(owner, entry.derivedFromId()));
    }
}
