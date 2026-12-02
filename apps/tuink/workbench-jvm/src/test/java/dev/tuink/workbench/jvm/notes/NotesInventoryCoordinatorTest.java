package dev.tuink.workbench.jvm.notes;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.editor.command.DocumentCommand;
import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.search.SearchOptions;
import dev.tuink.editor.session.document.EditorDocumentSession;
import dev.tuink.notes.NoteGroups;
import dev.tuink.notes.jvm.VaultConfiguration;
import dev.tuink.workbench.notes.NotesSearchController;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NotesInventoryCoordinatorTest {
    @TempDir Path root;
    private record Live(EditorDocumentSession document, Path path, AtomicInteger captures) implements NotesInventoryCoordinator.LiveDocument {
        public DocumentId id() { return document.documentId(); }
        public long revision() { return document.snapshot().revision(); }
        public boolean dirty() { return document.status().dirty(); }
        public long stateRevision() { return document.status().recoveryRevision(); }
        public DocumentSnapshot snapshot() { captures.incrementAndGet(); return document.snapshot(); }
        public int firstChangedLineSince(long revision) { return 0; }
    }
    private static void drain(NotesCatalogController catalog, Queue<Runnable> jobs) {
        long now = System.nanoTime();
        for (int i = 0; i < 20 && (catalog.busy() || !jobs.isEmpty()); i++) {
            while (!jobs.isEmpty()) jobs.remove().run();
            catalog.collect(now += 1_000_000_000L);
        }
        assertFalse(catalog.busy());
    }
    @Test void textChangesKeepMembershipButChangingScopeRevokesItsAuthority() throws Exception {
        Files.createDirectories(root.resolve("notes")); Files.createDirectories(root.resolve("attachments"));
        VaultConfiguration.create(new VaultConfiguration(root, "notes", "attachments", true), dev.tuink.editor.storage.StorageOperation.untracked());
        Path path = root.resolve("notes/one.md"); Files.writeString(path, "base");
        var jobs = new ArrayDeque<Runnable>(); var captures = new AtomicInteger(); var revoked = new AtomicInteger();
        var catalog = new NotesCatalogController(() -> {}, jobs::add);
        var search = new NotesSearchController(() -> {});
        try (var inventory = new NotesInventoryCoordinator(catalog, search, revoked::incrementAndGet)) {
            inventory.open(root, 0); drain(catalog, jobs);
            var document = EditorDocumentSession.create(new DocumentId("note"), List.of("base"));
            var live = new Live(document, path, captures);
            inventory.collect(List.of(live, live), System.nanoTime()); drain(catalog, jobs);
            inventory.collect(List.of(live), System.nanoTime()); assertEquals(1, captures.get());
            var all = Set.of(NoteGroups.Scope.all());
            inventory.update(true, true, all, "", SearchOptions.DEFAULT, System.nanoTime());
            long membership = inventory.membershipRevision(); int prior = revoked.get();
            document.execute(document.defaultViewId(), new DocumentCommand.Input("changed "));
            inventory.collect(List.of(live), System.nanoTime()); drain(catalog, jobs);
            inventory.update(true, true, all, "", SearchOptions.DEFAULT, System.nanoTime());
            assertEquals(membership, inventory.membershipRevision()); assertEquals(prior, revoked.get()); assertEquals(2, captures.get());
            inventory.update(true, true, Set.of(new NoteGroups.Scope(NoteGroups.Group.TRASH, "")), "", SearchOptions.DEFAULT, System.nanoTime());
            assertTrue(inventory.membershipRevision() > membership); assertEquals(prior + 1, revoked.get());
        }
    }
}
