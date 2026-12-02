package dev.tuink.workbench.jvm.notes;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.notes.NoteDocument;
import dev.tuink.notes.NotesSearch;
import dev.tuink.notes.jvm.VaultConfiguration;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NotesCatalogControllerTest {
    @Test void combinedSearchScopesUseAUniqueUnionAndKeepTrashExplicit() throws Exception {
        Path root = vault("scope-union");
        Path notes = root.resolve("notes");
        Files.writeString(notes.resolve("a.md"), "---\nfavorited: true\ntags: [Work/Java]\n---\n# A");
        Files.writeString(notes.resolve("b.md"), "---\ntags: [Work/Rust]\n---\n# B");
        Files.writeString(notes.resolve("c.md"), "---\nfavorited: true\ntags: [Personal]\n---\n# C");
        Files.writeString(notes.resolve("d.md"), "---\nfavorited: true\ndeleted: true\ntags: [Work/Java]\n---\n# D");
        Files.writeString(notes.resolve("e.md"), "# E");
        var favorite = new dev.tuink.notes.NoteGroups.Scope(dev.tuink.notes.NoteGroups.Group.FAVORITE, "");
        var work = new dev.tuink.notes.NoteGroups.Scope(dev.tuink.notes.NoteGroups.Group.TAGS, "Work");
        var javaScope = new dev.tuink.notes.NoteGroups.Scope(dev.tuink.notes.NoteGroups.Group.TAGS, "Work/Java");
        var trash = new dev.tuink.notes.NoteGroups.Scope(dev.tuink.notes.NoteGroups.Group.TRASH, "");
        Queue<Runnable> jobs = new ArrayDeque<>();
        try (var catalog = new NotesCatalogController(() -> {}, jobs::add)) {
            catalog.open(root); drain(catalog, jobs);
            assertEquals(5, catalog.notes().size());
            var union = catalog.searchSources(Set.of(favorite, work));
            assertEquals(Set.of(notes.resolve("a.md").toString(), notes.resolve("b.md").toString(), notes.resolve("c.md").toString()),
                union.stream().map(dev.tuink.notes.NotesSearch.Source::id).collect(java.util.stream.Collectors.toSet()));
            assertEquals(3, union.size(), "Overlapping group memberships must not duplicate a source");
            assertEquals(2, catalog.searchSources(Set.of(work, javaScope)).size(), "A parent tag includes its descendants exactly once");
            assertEquals(5, catalog.searchSources(Set.of(dev.tuink.notes.NoteGroups.Scope.all(), trash)).size());
            assertEquals(3, catalog.searchSources(Set.of(favorite, trash)).size());
            assertTrue(catalog.searchSources(Set.of()).isEmpty());
            assertEquals(catalog.searchSources(favorite).stream().map(dev.tuink.notes.NotesSearch.Source::id).toList(),
                catalog.searchSources(Set.of(favorite)).stream().map(dev.tuink.notes.NotesSearch.Source::id).toList());
            assertTrue(jobs.isEmpty(), "Changing Scope builds a view over the catalog without scheduling disk work");
        }
    }
    @TempDir Path directory;
    private long clock = System.nanoTime();

    @Test void configurationPublicationChangesTheIdentityEvenAfterTheFirstOpeningFrame() throws Exception {
        Path root = vault("project"); Files.writeString(root.resolve("notes/note.md"), "# Disk");
        Queue<Runnable> jobs = new ArrayDeque<>();
        try (var catalog = new NotesCatalogController(() -> {}, jobs::add)) {
            catalog.open(root); Object opening = catalog.identity();
            assertNull(catalog.configuration()); assertTrue(catalog.busy());
            drain(catalog, jobs);
            assertNotNull(catalog.configuration()); assertNotSame(opening, catalog.identity());
            assertEquals("Disk", catalog.notes().getFirst().title()); assertTrue(catalog.complete());
        }
    }

    @Test void aMissingOptionalConfigurationIsQuietForAnOrdinaryFolderAlias() throws Exception {
        assumeTrue(Files.getFileStore(directory).supportsFileAttributeView("posix"));
        Path ordinary = Files.createDirectory(directory.resolve("ordinary"));
        Path alias = Files.createSymbolicLink(directory.resolve("alias"), ordinary);
        Queue<Runnable> jobs = new ArrayDeque<>();
        try (var catalog = new NotesCatalogController(() -> {}, jobs::add)) {
            catalog.open(alias); drain(catalog, jobs);
            assertNull(catalog.configuration()); assertNull(catalog.warning()); assertTrue(catalog.notes().isEmpty());
            assertFalse(Files.exists(ordinary.resolve(".tuink")));
        }
    }

    @Test void changingTheProjectWhileItsOldOpeningRunsRejectsTheOldCatalog() throws Exception {
        Path old = vault("old"), next = vault("next");
        Files.writeString(old.resolve("notes/old.md"), "# Old"); Files.writeString(next.resolve("notes/next.md"), "# Next");
        Queue<Runnable> jobs = new ArrayDeque<>();
        try (var catalog = new NotesCatalogController(() -> {}, jobs::add)) {
            catalog.open(old); Runnable oldRead = jobs.remove();
            catalog.open(next); oldRead.run(); catalog.collect(now());
            assertNull(catalog.configuration()); assertTrue(catalog.notes().isEmpty());
            drain(catalog, jobs);
            assertEquals(next, catalog.configuration().configuration().root());
            assertEquals(List.of("Next"), catalog.notes().stream().map(NotesCatalogController.Note::title).toList());
        }
    }

    @Test void aLiveSourceWinsOverDiskRefreshAndItsLastDetachRestoresTheCurrentDisk() throws Exception {
        Path root = vault("priority"), path = Files.writeString(root.resolve("notes/note.md"), "# Disk");
        Queue<Runnable> jobs = new ArrayDeque<>();
        try (var catalog = new NotesCatalogController(() -> {}, jobs::add)) {
            catalog.open(root); drain(catalog, jobs);
            var source = source(path, 1, "---\ntitle: Live\nfavorited: true\n---\n# Body");
            catalog.sources(List.of(source), now()); drain(catalog, jobs);
            assertEquals("Live", catalog.note(path).title()); assertNotNull(catalog.note(path).source());
            Files.writeString(path, "# Updated disk"); catalog.refresh(path); drain(catalog, jobs);
            assertEquals("Live", catalog.note(path).title());
            assertEquals("Updated disk", catalog.note(path).disk().effectiveTitle());
            catalog.sources(List.of(), now()); drain(catalog, jobs);
            assertEquals("Updated disk", catalog.note(path).title()); assertNull(catalog.note(path).source());
        }
    }

    @Test void anOldLiveParseCannotPublishForANewerSourceRevision() throws Exception {
        Path root = vault("versions"), path = Files.writeString(root.resolve("notes/note.md"), "# Disk");
        Queue<Runnable> jobs = new ArrayDeque<>();
        try (var catalog = new NotesCatalogController(() -> {}, jobs::add)) {
            catalog.open(root); drain(catalog, jobs);
            var old = source(path, 1, "# Old live"); var current = source(path, 2, "# Current live");
            catalog.sources(List.of(old), now()); catalog.collect(now()); Runnable oldParse = jobs.remove();
            catalog.sources(List.of(current), now()); oldParse.run(); catalog.collect(now());
            assertNotEquals("Old live", catalog.note(path).title());
            drain(catalog, jobs);
            assertEquals("Current live", catalog.note(path).title()); assertEquals(current.version(), catalog.note(path).version());
        }
    }

    @Test void acceptedMetadataEditsChangePreviouslyExcludedMembershipImmediatelyWithoutAnotherRead() throws Exception {
        Path root = vault("membership"), path = Files.writeString(root.resolve("notes/note.md"), "# Not favorite");
        Queue<Runnable> jobs = new ArrayDeque<>();
        try (var catalog = new NotesCatalogController(() -> {}, jobs::add)) {
            catalog.open(root); drain(catalog, jobs);
            var scope = new dev.tuink.notes.NoteGroups.Scope(dev.tuink.notes.NoteGroups.Group.FAVORITE, "");
            assertTrue(catalog.searchSources(scope).isEmpty());
            String raw = "---\ntitle: Favorite\nfavorited: true\n---\n# Body";
            catalog.prepared(source(path, 1, raw), NoteDocument.parse(raw, "note.md"), now());
            assertEquals(List.of(path.toString()), catalog.searchSources(scope).stream().map(dev.tuink.notes.NotesSearch.Source::id).toList());
            assertTrue(jobs.isEmpty(), "Accepted prepared metadata must not start a duplicate source read");
            assertTrue(catalog.complete());
        }
    }

    @Test void aKnownPublicationRereadsOnlyItsPathAndClosedCatalogsRejectLateResults() throws Exception {
        Path root = vault("targeted"), a = Files.writeString(root.resolve("notes/a.md"), "# A"), b = Files.writeString(root.resolve("notes/b.md"), "# B");
        Queue<Runnable> jobs = new ArrayDeque<>();
        try (var catalog = new NotesCatalogController(() -> {}, jobs::add)) {
            catalog.open(root); drain(catalog, jobs);
            Files.writeString(a, "# Changed A"); Files.writeString(b, "# Changed B");
            catalog.refresh(a); assertFalse(catalog.complete()); drain(catalog, jobs);
            assertEquals("Changed A", catalog.note(a).title());
            assertEquals("B", catalog.note(b).title(), "An unrelated file is not rescanned by a known Save receipt");
            catalog.refresh(); drain(catalog, jobs); assertEquals("Changed B", catalog.note(b).title());
            catalog.refresh(a); catalog.collect(now()); Runnable late = jobs.remove();
            catalog.close(); late.run(); catalog.collect(now());
            assertTrue(catalog.notes().isEmpty()); assertNull(catalog.configuration());
        }
    }

    @Test void aStatusOnlyRefreshFailureAdvancesObservationRevisionAndKeepsKnownRows() throws Exception {
        Path root = vault("status"); Files.writeString(root.resolve("notes/note.md"), "# Known note");
        Queue<Runnable> jobs = new ArrayDeque<>();
        try (var catalog = new NotesCatalogController(() -> {}, jobs::add)) {
            catalog.open(root); drain(catalog, jobs); var rows = catalog.notes();
            Files.move(root.resolve("notes"), root.resolve("temporarily-unavailable"));
            catalog.refresh(); long pending = catalog.revision(); drain(catalog, jobs);
            assertSame(rows, catalog.notes());
            assertTrue(catalog.revision() > pending, "A failed refresh must publish its changed observation even when the rows stay equal");
            assertFalse(catalog.complete()); assertNotNull(catalog.warning());
            Files.move(root.resolve("temporarily-unavailable"), root.resolve("notes"));
            catalog.refresh(); drain(catalog, jobs);
            assertTrue(catalog.complete()); assertNull(catalog.warning());
        }
    }

    @Test void unchangedHeaderAndTitlePrefixesFastForwardBodyAndSaveRevisionsWithoutParsing() throws Exception {
        Path root = vault("prefix"), path = Files.writeString(root.resolve("notes/note.md"), "# Disk");
        Queue<Runnable> jobs = new ArrayDeque<>();
        try (var catalog = new NotesCatalogController(() -> {}, jobs::add)) {
            catalog.open(root); drain(catalog, jobs);
            String raw = "---\ntitle: Stable\nfavorited: false\n---\nBody";
            var original = source(path, 1, raw); catalog.sources(List.of(original), now()); drain(catalog, jobs);
            var changed = new NotesCatalogController.Source(path, new DocumentSnapshot(original.snapshot().documentId(), 2,
                List.of((raw + " changed").split("\n", -1))), true, 2, 1, 4);
            catalog.sources(List.of(changed), now());
            assertFalse(catalog.membershipPending()); assertFalse(catalog.busy()); assertTrue(jobs.isEmpty());
            assertEquals("Stable", catalog.note(path).title()); assertEquals(changed.version(), catalog.note(path).version());
            var saved = new NotesCatalogController.Source(path, changed.snapshot(), false, 3, 2, 5);
            catalog.sources(List.of(saved), now()); drain(catalog, jobs);
            assertEquals("Stable", catalog.note(path).title()); assertEquals(saved.version(), catalog.note(path).version());
        }
    }

    @Test void aHeaderChangeFollowedByABodyChangeKeepsCoverageFencedUntilTheCurrentParse() throws Exception {
        Path root = vault("header-proof"), path = Files.writeString(root.resolve("notes/note.md"), "# Disk");
        Queue<Runnable> jobs = new ArrayDeque<>();
        try (var catalog = new NotesCatalogController(() -> {}, jobs::add)) {
            catalog.open(root); drain(catalog, jobs);
            String raw = "---\ntitle: Stable\nfavorited: false\n---\nBody";
            var original = source(path, 1, raw); catalog.sources(List.of(original), now()); drain(catalog, jobs);
            String header = raw.replace("false", "true");
            catalog.sources(List.of(new NotesCatalogController.Source(path, new DocumentSnapshot(original.snapshot().documentId(), 2,
                List.of(header.split("\n", -1))), true, 2, 1, 2)), now());
            assertTrue(catalog.membershipPending());
            catalog.sources(List.of(new NotesCatalogController.Source(path, new DocumentSnapshot(original.snapshot().documentId(), 3,
                List.of((header + " later body").split("\n", -1))), true, 3, 1, 2)), now());
            assertTrue(catalog.membershipPending(), "Evidence stays relative to the parsed revision, including its earlier header edit");
            drain(catalog, jobs);
            assertFalse(catalog.membershipPending()); assertTrue(catalog.note(path).metadata().favorited());
        }
    }

    @Test void aSettledLiveReadFailureAllowsPartialSearchWithoutRepeatedReadsAndFencesTheNextTextRevision() throws Exception {
        Path root = vault("failed-live"), failedPath = Files.writeString(root.resolve("notes/large.md"), "# Old disk");
        Path validPath = Files.writeString(root.resolve("notes/valid.md"), "# Valid\nneedle body");
        Queue<Runnable> jobs = new ArrayDeque<>();
        int[] lengthChecks = {0};
        ImmutableLineSource oversized = new ImmutableLineSource() {
            @Override public int lineCount() { return 1; }
            @Override public ImmutableText lineText(int line) { throw new AssertionError("The known oversized note must not be materialized"); }
            @Override public long utf16Length() { lengthChecks[0]++; return 32L * 1024 * 1024 + 1; }
        };
        var id = new DocumentId("oversized-live");
        var snapshot = DocumentSnapshot.fromSource(id, 1, oversized);
        var source = new NotesCatalogController.Source(failedPath, snapshot, true, 1);
        try (var catalog = new NotesCatalogController(() -> {}, jobs::add)) {
            catalog.open(root); drain(catalog, jobs);
            catalog.sources(List.of(source), now());
            assertTrue(catalog.membershipPending());
            drain(catalog, jobs);
            assertFalse(catalog.membershipPending(), "An accepted failure settles the current revision instead of waiting forever");
            assertFalse(catalog.complete(), "Unknown metadata remains visibly incomplete");
            assertTrue(catalog.note(failedPath).warnings().getFirst().contains("metadata read limit"));
            assertEquals(1, lengthChecks[0]);

            for (int request = 0; request < 2; request++) {
                var events = new ArrayList<NotesSearch.Event>();
                NotesSearch.run(new NotesSearch.Request("needle", false, 100), catalog.searchSources(dev.tuink.notes.NoteGroups.Scope.all()), () -> false, events::add);
                var finished = (NotesSearch.Finished) events.getLast();
                assertEquals(NotesSearch.Outcome.PARTIAL, finished.outcome());
                assertEquals(1, finished.matchingNotes()); assertEquals(1, finished.skipped());
                assertTrue(events.stream().filter(NotesSearch.Matches.class::isInstance).map(NotesSearch.Matches.class::cast)
                    .flatMap(batch -> batch.hits().stream()).anyMatch(hit -> hit.id().equals(validPath.toString())));
                assertTrue(events.stream().filter(NotesSearch.Issue.class::isInstance).map(NotesSearch.Issue.class::cast)
                    .anyMatch(issue -> issue.id().equals(failedPath.toString()) && issue.reason().contains("metadata read limit")));
                catalog.sources(List.of(source), now()); catalog.collect(now());
            }
            assertEquals(1, lengthChecks[0], "Search and unchanged owner turns reuse the accepted failure without rereading");
            assertTrue(jobs.isEmpty()); assertFalse(catalog.busy());

            var newText = new NotesCatalogController.Source(failedPath, DocumentSnapshot.fromSource(id, 2, oversized), true, 2, 1, Integer.MAX_VALUE);
            catalog.sources(List.of(newText), now());
            assertTrue(catalog.membershipPending(), "A failed projection cannot prove any prefix for a newer text revision");
            drain(catalog, jobs);
            assertFalse(catalog.membershipPending()); assertFalse(catalog.complete()); assertEquals(2, lengthChecks[0]);
            catalog.refresh(); drain(catalog, jobs);
            assertEquals(3, lengthChecks[0], "An explicit refresh can retry a settled failure");
            assertFalse(catalog.membershipPending());
        }
    }

    private Path vault(String name) throws Exception {
        Path root = Files.createDirectory(directory.resolve(name)).toRealPath();
        VaultConfiguration.create(new VaultConfiguration(root, "notes", "attachments", true), StorageOperation.untracked());
        return root;
    }
    private static NotesCatalogController.Source source(Path path, long revision, String raw) {
        return new NotesCatalogController.Source(path, new DocumentSnapshot(new DocumentId("live-note"), revision, List.of(raw.split("\n", -1))), true, revision);
    }
    private long now() { return clock += TimeUnit.SECONDS.toNanos(2); }
    private void drain(NotesCatalogController catalog, Queue<Runnable> jobs) {
        for (int turn = 0; turn < 20 && catalog.busy(); turn++) {
            catalog.collect(now()); if (!jobs.isEmpty()) jobs.remove().run(); catalog.collect(now());
        }
        assertFalse(catalog.busy(), "The deterministic catalog worker did not drain");
        assertTrue(jobs.isEmpty());
    }
}
