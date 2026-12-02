package dev.tuink.tui;

import dev.tuink.workbench.jvm.notes.NotesCatalogController;
import dev.tuink.workbench.notes.NotesSearchController;
import dev.tuink.workbench.jvm.files.FileOperationWorkflow;
import dev.tuink.workbench.concurrent.DocumentIoController;
import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import dev.tuink.core.EditorClipboard;
import dev.tuink.editor.command.DocumentCommand;
import dev.tuink.editor.document.TextPosition;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.notes.NoteDocument;
import dev.tuink.notes.NotesSearch;
import dev.tuink.notes.jvm.VaultConfiguration;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.Semaphore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NotesWorkbenchTest {
    @TempDir Path directory;

    @Test void delayedConfigurationAdmissionAutomaticallyEntersNotesOnceAndExplicitExitStaysExited() throws Exception {
        Path root = vault("automatic");
        try (var h = new Harness(root)) {
            assertFalse(h.ui.sidebar.notesMode()); h.workbench.tick(h.now());
            h.drain(); assertTrue(h.ui.sidebar.notesMode());
            long entered = h.workbench.modeGeneration(); h.workbench.mode(true); assertEquals(entered, h.workbench.modeGeneration());
            h.workbench.mode(false); h.drain();
            assertFalse(h.ui.sidebar.notesMode());
            assertEquals(entered + 1, h.workbench.modeGeneration());
            h.workbench.refresh(); h.drain();
            assertFalse(h.ui.sidebar.notesMode(), "Refresh must not undo an explicit Exit for this open lifetime");
            assertEquals(entered + 1, h.workbench.modeGeneration());
        }
    }

    @Test void aPropertiesCommandForAClosedNoteSurvivesItsDiskToLiveAdmission() throws Exception {
        Path root = vault("properties"), path = Files.writeString(root.resolve("notes/note.md"), raw("Original", false));
        try (var h = new Harness(root)) {
            h.drain(); h.workbench.action(action(NotesPanel.Kind.PROPERTIES, path));
            var request = h.host.opens.remove();
            assertFalse(request.applyOpeningPreferences(), "Properties must retain its Source for editing");
            var source = h.source(path); h.workbench.tick(h.now());
            assertInstanceOf(NotesCatalogController.Version.class, h.workbench.catalog.note(path).version());
            assertTrue(h.workbench.opened(request, source)); h.pages();
            assertNotNull(h.ui.notesDialog); assertEquals(NotesDialogs.Mode.PROPERTIES, h.ui.notesDialog.mode);
            assertEquals("Original", h.ui.notesDialog.title.text());

            var form = h.ui.notesDialog; form.title.set("Stale form");
            source.execute(new DocumentCommand.MoveTo(new TextPosition(4, 4), false));
            source.execute(new DocumentCommand.Paste(" changed elsewhere"));
            String changed = text(source);
            h.workbench.dialog(new NotesDialogs.Action(NotesDialogs.Kind.APPLY, form.draft(), null));
            assertNotNull(form.error); assertTrue(h.pageJobs.isEmpty()); assertEquals(changed, text(source));
            assertSame(form, h.ui.notesDialog);
        }
    }

    @Test void normalNoteReadingOptsIntoOpeningPreferencesOnlyAfterTheExactRequestIsAccepted() throws Exception {
        Path root = vault("read-opening"), path = Files.writeString(root.resolve("notes/note.md"), raw("A", false));
        try (var h = new Harness(root)) {
            h.drain(); var source = h.source(path); h.drain();
            h.workbench.action(action(NotesPanel.Kind.OPEN, path));
            var request = h.host.opens.remove();
            assertTrue(request.applyOpeningPreferences());
            var accepted = new ArrayList<TuiDocumentSession>();
            var observed = new NotesWorkbench.OpenRequest(request.vault(), request.authorization(), request.path(), request.version(),
                accepted::add, request.applyOpeningPreferences());
            assertTrue(h.workbench.opened(observed, source)); assertEquals(List.of(source), accepted);
            var legacy = new NotesWorkbench.OpenRequest(request.vault(), request.authorization(), request.path(), request.version(), accepted::add);
            assertFalse(legacy.applyOpeningPreferences(), "Legacy and editing/navigation requests keep Source-only behavior");

            source.execute(new DocumentCommand.MoveTo(new TextPosition(4, 4), false));
            source.execute(new DocumentCommand.Paste(" draft"));
            assertFalse(h.workbench.opened(observed, source), "A changed version cannot authorize a presentation switch");
            assertEquals(List.of(source), accepted);
            h.workbench.cancel();
            assertFalse(h.workbench.opened(observed, source), "A revoked request remains rejected even in the same vault");
            assertEquals(List.of(source), accepted);
        }
    }

    @Test void createdNotesKeepSourceOpeningIndependentOfTheReadingPreferences() throws Exception {
        Path root = vault("created-opening");
        try (var h = new Harness(root)) {
            h.drain(); h.workbench.create(); var form = h.ui.notesDialog; form.title.set("Created");
            h.workbench.dialog(new NotesDialogs.Action(NotesDialogs.Kind.APPLY, form.draft(), null));
            h.ioJobs.remove().run(); h.io.collect();
            var request = h.host.opens.remove();
            assertEquals(root.resolve("notes/Created.md"), request.path());
            assertFalse(request.applyOpeningPreferences(), "A newly created note must open an editable Source");
            var source = h.source(request.path());
            assertTrue(h.workbench.opened(request, source));
            assertFalse(source.view().state().isDirty());
        }
    }

    @Test void automaticOpeningChangesOnlyAfterPublicationAndNeverSwitchesTheCurrentModeOrEditsSources() throws Exception {
        Path root = vault("automatic-toggle"), path = Files.writeString(root.resolve("notes/note.md"), raw("Original", false));
        try (var h = new Harness(root)) {
            h.drain(); var source = h.source(path); h.drain();
            source.execute(new DocumentCommand.MoveTo(new TextPosition(4, 4), false));
            source.execute(new DocumentCommand.Paste(" unsaved")); h.drain();
            var snapshot = source.document().snapshot(); var binding = source.document().binding();
            byte[] configBefore = Files.readAllBytes(root.resolve(".tuink/vault.json"));
            long mode = h.workbench.modeGeneration();
            assertTrue(h.ui.notesAutomatic); assertTrue(h.ui.sidebar.notesMode());
            h.workbench.toggleAutomatic();
            assertTrue(h.io.busy()); assertTrue(h.ui.notesAutomatic, "The checkbox follows accepted configuration, not an optimistic click");
            assertArrayEquals(configBefore, Files.readAllBytes(root.resolve(".tuink/vault.json")));
            h.ioJobs.remove().run(); h.io.collect(); h.drain();
            assertFalse(h.ui.notesAutomatic); assertFalse(VaultConfiguration.read(root).configuration().automatic());
            assertTrue(h.ui.sidebar.notesMode()); assertEquals(mode, h.workbench.modeGeneration());
            assertEquals(snapshot, source.document().snapshot()); assertEquals(binding, source.document().binding());
            assertTrue(source.view().state().isDirty()); assertEquals(raw("Original", false), Files.readString(path));

            h.workbench.mode(false); h.drain(); mode = h.workbench.modeGeneration();
            h.workbench.toggleAutomatic(); h.drain();
            assertTrue(h.ui.notesAutomatic); assertTrue(VaultConfiguration.read(root).configuration().automatic());
            assertFalse(h.ui.sidebar.notesMode(), "Enabling future automatic opening must not undo an explicit Exit now");
            assertEquals(mode, h.workbench.modeGeneration());
            assertEquals(snapshot, source.document().snapshot()); assertTrue(source.view().state().isDirty());
            assertEquals(raw("Original", false), Files.readString(path));
            h.ui.openProject(root); h.workbench.openProject(root); h.drain();
            assertTrue(h.ui.notesAutomatic); assertTrue(h.ui.sidebar.notesMode(), "The next open lifetime uses the persisted preference");
        }
    }

    @Test void aConfigurationConflictKeepsTheAcceptedCheckboxAndPreservesTheExternalFile() throws Exception {
        Path root = vault("automatic-conflict");
        try (var h = new Harness(root)) {
            h.drain(); var accepted = h.workbench.catalog.configuration();
            long mode = h.workbench.modeGeneration();
            h.workbench.toggleAutomatic();
            var external = new VaultConfiguration(root, "other-notes", "other-attachments", true);
            VaultConfiguration.replace(accepted, external, StorageOperation.untracked());
            byte[] changed = Files.readAllBytes(root.resolve(".tuink/vault.json"));
            h.ioJobs.remove().run(); h.io.collect(); h.drain();
            assertArrayEquals(changed, Files.readAllBytes(root.resolve(".tuink/vault.json")));
            assertSame(accepted, h.workbench.catalog.configuration()); assertTrue(h.ui.notesAutomatic);
            assertTrue(h.ui.sidebar.notesMode()); assertEquals(mode, h.workbench.modeGeneration());
            assertTrue(h.host.notices.stream().anyMatch(message -> message.contains("configuration changed")));
        }
    }

    @Test void cancelledAndPublishedAutomaticReceiptsCannotChangeTheNextVault() throws Exception {
        for (boolean published : new boolean[] {false, true}) {
            Path root = vault("automatic-old-" + published), next = vault("automatic-next-" + published);
            byte[] nextBytes = Files.readAllBytes(next.resolve(".tuink/vault.json"));
            try (var h = new Harness(root)) {
                h.drain(); h.workbench.toggleAutomatic();
                if (published) h.ioJobs.remove().run();
                h.ui.openProject(next); h.workbench.openProject(next);
                h.io.collect(); h.drain();
                assertEquals(next, h.workbench.catalog.configuration().configuration().root());
                assertTrue(h.ui.notesAutomatic); assertTrue(h.ui.sidebar.notesMode());
                assertArrayEquals(nextBytes, Files.readAllBytes(next.resolve(".tuink/vault.json")));
                assertEquals(!published, VaultConfiguration.read(root).configuration().automatic(),
                    "Before-publication cancellation preserves the file; a won publication keeps its actual outcome");
                if (published) assertTrue(h.host.notices.stream().anyMatch(message -> message.contains(root.resolve(".tuink/vault.json").toString())));
            }
        }
    }

    @Test void anAutomaticFalseVaultStillAllowsExplicitNotesAdmission() throws Exception {
        Path root = vault("automatic-off");
        var loaded = VaultConfiguration.read(root);
        VaultConfiguration.replace(loaded, new VaultConfiguration(root, "notes", "attachments", false), StorageOperation.untracked());
        try (var h = new Harness(root)) {
            h.drain(); assertTrue(h.ui.notesAvailable); assertFalse(h.ui.notesAutomatic);
            assertTrue(h.ui.sidebar.notesMode());
            assertFalse(h.ui.sidebar.expanded(SidebarState.Content.NOTES));
            assertFalse(h.ui.sidebar.expanded(SidebarState.Content.NOTE_SEARCH));
            h.workbench.mode(true);
            assertTrue(h.ui.sidebar.notesMode()); assertFalse(h.ui.notesAutomatic);
            assertFalse(VaultConfiguration.read(root).configuration().automatic(), "Explicit opening must not rewrite the automatic preference");
        }
    }

    @Test void standaloneVaultConfigurationDoesNotRequireAnOpenedFolder() throws Exception {
        Path root = vault("standalone-settings");
        try (var h = new Harness(root)) {
            h.drain(); h.ui.project.close();
            h.workbench.toggleAutomatic(); h.drain();
            assertFalse(VaultConfiguration.read(root).configuration().automatic());
            assertFalse(h.ui.notesAutomatic);
            h.workbench.settings(false);
            var form = h.ui.notesDialog;
            assertNotNull(form); form.notesDirectory.set("other-notes");
            h.workbench.dialog(new NotesDialogs.Action(NotesDialogs.Kind.APPLY, form.draft(), null)); h.drain();
            assertNull(h.ui.notesDialog); assertNull(h.ui.project.root());
            assertEquals("other-notes", VaultConfiguration.read(root).configuration().notesDirectory());
            assertEquals(root, h.workbench.catalog.configuration().configuration().root());
        }
    }

    @Test void cancellingAPreparedPropertyEditCannotModifyTextOrCloseTheNextDialog() throws Exception {
        Path root = vault("cancel-edit"), path = Files.writeString(root.resolve("notes/note.md"), raw("Original", false));
        try (var h = new Harness(root)) {
            h.drain(); var source = h.source(path); h.drain();
            h.workbench.action(action(NotesPanel.Kind.PROPERTIES, path)); h.admit(); h.pages();
            var form = h.ui.notesDialog; form.title.set("Must not publish");
            h.workbench.dialog(new NotesDialogs.Action(NotesDialogs.Kind.APPLY, form.draft(), null));
            assertFalse(h.pageJobs.isEmpty());
            h.workbench.cancel(); h.workbench.create(); var next = h.ui.notesDialog;
            h.pages();
            assertSame(next, h.ui.notesDialog); assertEquals(NotesDialogs.Mode.NEW, next.mode);
            assertEquals("Original", NoteDocument.parse(text(source), "note.md").metadata().title());
        }
    }

    @Test void metadataActionsUseTheirCapturedPathAndPublishMembershipBeforeAnotherCatalogRead() throws Exception {
        Path root = vault("captured"), a = Files.writeString(root.resolve("notes/a.md"), raw("A", false)),
            b = Files.writeString(root.resolve("notes/b.md"), raw("B", false));
        try (var h = new Harness(root)) {
            h.drain(); var first = h.source(a); var second = h.source(b); h.drain();
            h.host.active = first; h.ui.sidebar.focused = false;
            h.workbench.action(action(NotesPanel.Kind.FAVORITE, b));
            assertEquals(b, h.host.opens.peek().path()); h.admit(); h.pages();
            assertFalse(NoteDocument.parse(text(first), "a.md").metadata().favorited());
            assertTrue(NoteDocument.parse(text(second), "b.md").metadata().favorited());
            assertEquals(List.of(b.toString()), h.workbench.catalog.searchSources(new dev.tuink.notes.NoteGroups.Scope(dev.tuink.notes.NoteGroups.Group.FAVORITE, ""))
                .stream().map(NotesSearch.Source::id).toList());
            h.ui.readingModeSetting = true;
            h.workbench.action(action(NotesPanel.Kind.FAVORITE, b)); h.admit(); h.pages();
            assertTrue(NoteDocument.parse(text(second), "b.md").metadata().favorited());
            assertTrue(h.host.notices.stream().anyMatch(message -> message.contains("Reading mode")));
        }
    }

    @Test void titleHitsUseTheirProjectionAndBodyHitsCannotSelectHiddenMetadata() throws Exception {
        var projected = NoteDocument.parse("---\ntitle: \"A\\u0020B\"\n---\n😀 body", "different.md");
        var title = new NotesSearch.Hit("note", new Object(), NotesSearch.Kind.TITLE, 0, 3, "A B", 0, projected.bodyStart());
        assertEquals(new TextPosition(3, 0), NotesWorkbench.matchRange(projected, title, "A B", true).start());
        int at = projected.raw().indexOf("body");
        var body = new NotesSearch.Hit("note", new Object(), NotesSearch.Kind.BODY, at, at + 4, "😀 body", projected.bodyStart(), projected.bodyStart());
        assertEquals(new TextPosition(3, 3), NotesWorkbench.matchRange(projected, body, "body", true).start());
        int metadata = projected.raw().indexOf("title");
        var forged = new NotesSearch.Hit("note", new Object(), NotesSearch.Kind.BODY, metadata, metadata + 5, "title", metadata, projected.bodyStart());
        assertThrows(IOException.class, () -> NotesWorkbench.matchRange(projected, forged, "title", true));
        var empty = NoteDocument.parse("---\ntitle: Only\n---\n", "file.md");
        var hit = new NotesSearch.Hit("note", new Object(), NotesSearch.Kind.TITLE, 0, 4, "Only", 0, empty.bodyStart());
        var range = NotesWorkbench.matchRange(empty, hit, "Only", true);
        assertEquals(new TextPosition(3, 0), range.start()); assertTrue(range.isEmpty());
    }

    @Test void creationCancellationBeforePublicationKeepsTheFileAbsent() throws Exception {
        Path root = vault("cancel-create");
        try (var h = new Harness(root)) {
            h.drain(); h.workbench.create(); var form = h.ui.notesDialog; form.title.set("Cancelled");
            h.workbench.dialog(new NotesDialogs.Action(NotesDialogs.Kind.APPLY, form.draft(), null));
            h.workbench.cancel(); h.ioJobs.remove().run(); h.io.collect();
            assertFalse(Files.exists(root.resolve("notes/Cancelled.md"))); assertTrue(h.host.opens.isEmpty());
        }
    }

    @Test void aPublishedCreateReceiptIsKeptAfterFolderChangeButCannotOpenItsSourceThere() throws Exception {
        Path root = vault("published"), next = vault("other");
        try (var h = new Harness(root)) {
            h.drain(); h.workbench.create(); var form = h.ui.notesDialog; form.title.set("Created");
            h.workbench.dialog(new NotesDialogs.Action(NotesDialogs.Kind.APPLY, form.draft(), null));
            h.ioJobs.remove().run();
            Path created = root.resolve("notes/Created.md"); assertTrue(Files.exists(created));
            h.ui.project.open(next); h.workbench.openProject(next); h.io.collect(); h.drain();
            assertTrue(h.host.opens.isEmpty()); assertTrue(h.workbench.catalog.notes().isEmpty());
            var metadata = NoteDocument.parse(Files.readString(created), "Created.md").metadata();
            assertNotNull(metadata.created()); assertEquals(metadata.created(), metadata.modified());
            assertTrue(h.host.notices.stream().anyMatch(message -> message.contains(created.toString())));
        }
    }

    @Test void aRawHeaderEditFencesCompletedExcludedCoverageBeforeItsMetadataParse() throws Exception {
        Path root = vault("raw-header"), path = Files.writeString(root.resolve("notes/note.md"), raw("Excluded", false) + " needle");
        try (var h = new Harness(root)) {
            h.drain(); var source = h.source(path); h.drain(); h.favoriteSearch();
            long originalGeneration = h.workbench.search.generation(); assertTrue(h.workbench.search.state().hits().isEmpty());
            source.execute(new DocumentCommand.Select(DocumentCommand.SelectionAction.RESTORE, new TextPosition(2, 16), new TextPosition(2, 11)));
            source.execute(new DocumentCommand.Paste("true")); h.workbench.tick(h.now());
            assertTrue(h.workbench.catalog.membershipPending()); assertTrue(h.workbench.search.state().stale());
            assertNull(h.workbench.search.state().finished()); assertNotEquals(originalGeneration, h.workbench.search.generation());
            source.execute(new DocumentCommand.MoveTo(new TextPosition(4, source.document().snapshot().line(4).length()), false));
            source.execute(new DocumentCommand.Paste(" later body")); h.workbench.tick(h.now());
            assertTrue(h.workbench.catalog.membershipPending(), "A later body edit cannot hide the earlier unparsed header change");
            assertNull(h.workbench.search.state().finished());
            h.drain(); h.awaitSearch();
            assertEquals(NotesSearch.Outcome.COMPLETE, h.workbench.search.state().finished().outcome());
            assertEquals(1, h.workbench.search.state().finished().matchingNotes());
            assertEquals(path.toString(), h.workbench.search.state().hits().getFirst().id());
        }
    }

    @Test void anExcludedBodyEditKeepsAcceptedCoverageAndDoesNotStartAMetadataWorker() throws Exception {
        Path root = vault("raw-body"), path = Files.writeString(root.resolve("notes/note.md"), raw("Excluded", false));
        try (var h = new Harness(root)) {
            h.drain(); var source = h.source(path); h.drain(); h.favoriteSearch();
            long generation = h.workbench.search.generation(); var finished = h.workbench.search.state().finished();
            source.execute(new DocumentCommand.MoveTo(new TextPosition(4, 4), false));
            source.execute(new DocumentCommand.Paste(" unrelated body")); h.workbench.tick(h.now());
            assertFalse(h.workbench.catalog.membershipPending()); assertFalse(h.workbench.catalog.busy()); assertTrue(h.catalogJobs.isEmpty());
            assertEquals(generation, h.workbench.search.generation()); assertSame(finished, h.workbench.search.state().finished());
            assertFalse(h.workbench.search.state().stale());
        }
    }

    @Test void overlappingSearchScopesReadEachNoteOnceAndSurviveCatalogUpdatesWithoutChangingOverview() throws Exception {
        Path root = vault("multi-scope");
        Path a = Files.writeString(root.resolve("notes/a.md"), raw("A", true).replace("favorited:", "tags: [Work]\nfavorited:") + " needle");
        Path b = Files.writeString(root.resolve("notes/b.md"), raw("B", false).replace("favorited:", "tags: [Work/Java]\nfavorited:") + " needle");
        Files.writeString(root.resolve("notes/c.md"), raw("C", false).replace("favorited:", "tags: [Home]\nfavorited:") + " needle");
        Files.writeString(root.resolve("notes/trash.md"), raw("Trash", true).replace("favorited:", "tags: [Work]\ndeleted: true\nfavorited:") + " needle");
        var selected = Set.of(new dev.tuink.notes.NoteGroups.Scope(dev.tuink.notes.NoteGroups.Group.FAVORITE, ""), new dev.tuink.notes.NoteGroups.Scope(dev.tuink.notes.NoteGroups.Group.TAGS, "Work"));
        try (var h = new Harness(root)) {
            h.drain(); dev.tuink.notes.NoteGroups.Scope overview = h.ui.sidebar.notes.scope();
            h.scopedSearch(selected, "needle");
            assertEquals(selected, h.ui.sidebar.notesSearch.selectedScopes());
            assertEquals(overview, h.ui.sidebar.notes.scope(), "Search selection must not select a different overview group");
            assertEquals(Set.of(a.toString(), b.toString()), h.workbench.search.state().hits().stream().map(NotesSearch.Hit::id)
                .collect(java.util.stream.Collectors.toSet()));
            assertEquals(2, h.workbench.search.state().finished().notes());
            assertEquals(2, h.workbench.search.state().finished().matchingNotes());
            assertEquals(2, h.workbench.search.state().finished().matches(), "Overlap between Favorite and tag scopes cannot duplicate matches");
            h.workbench.refresh(); h.drain(); h.awaitSearch();
            assertEquals(selected, h.ui.sidebar.notesSearch.selectedScopes(), "A catalog render cannot collapse a chosen scope set to the overview singleton");
            h.workbench.mode(false); h.workbench.mode(true);
            assertEquals(selected, h.ui.sidebar.notesSearch.selectedScopes(), "Reopening Notes/Search preserves the current user's scope set");

            var favorite = new dev.tuink.notes.NoteGroups.Scope(dev.tuink.notes.NoteGroups.Group.FAVORITE, "");
            h.ui.sidebar.notes.selectScope(favorite);
            h.workbench.action(new NotesPanel.Action(NotesPanel.Kind.SCOPE_CHANGED, null, favorite));
            assertEquals(Set.of(favorite), h.ui.sidebar.notesSearch.selectedScopes(), "An explicit overview group change intentionally resets the search scope");
        }
    }

    @Test void anEmptySearchScopeSetMeansZeroNotesAndReopeningTheProjectRestoresASingleOverviewScope() throws Exception {
        Path root = vault("empty-scope"); Files.writeString(root.resolve("notes/note.md"), raw("A", true) + " needle");
        try (var h = new Harness(root)) {
            h.drain(); h.scopedSearch(Set.of(), "needle");
            assertTrue(h.ui.sidebar.notesSearch.selectedScopes().isEmpty());
            assertTrue(h.workbench.search.state().hits().isEmpty());
            assertEquals(0, h.workbench.search.state().finished().notes());
            assertEquals(0, h.workbench.search.state().finished().matches());
            assertEquals(NotesSearch.Outcome.COMPLETE, h.workbench.search.state().finished().outcome());
            h.ui.openProject(root); h.workbench.openProject(root);
            assertEquals(Set.of(h.ui.sidebar.notes.scope()), h.ui.sidebar.notesSearch.selectedScopes());
            h.drain();
        }
    }

    @Test void changingSearchScopesRejectsBothOldRowsAndAnAlreadyPreparedHitNavigation() throws Exception {
        Path root = vault("scope-navigation"), path = Files.writeString(root.resolve("notes/note.md"), raw("A", true) + " needle");
        var favorite = new dev.tuink.notes.NoteGroups.Scope(dev.tuink.notes.NoteGroups.Group.FAVORITE, "");
        try (var h = new Harness(root)) {
            h.drain(); var source = h.source(path); h.drain();
            h.scopedSearch(Set.of(dev.tuink.notes.NoteGroups.Scope.all(), favorite), "needle");
            var hit = h.workbench.search.state().hits().getFirst(); long generation = h.workbench.search.generation();
            var cursor = source.view().state().getCursor();
            h.workbench.searchAction(new NotesSearchPanel.Action(NotesSearchPanel.Kind.OPEN_HIT, dev.tuink.notes.NoteGroups.Scope.all(), hit, generation,
                h.ui.sidebar.notesSearch.selectedScopes()));
            assertFalse(h.host.opens.peek().applyOpeningPreferences(), "Raw hit navigation must retain the Source and its selection coordinates");
            h.admit(); assertFalse(h.pageJobs.isEmpty());
            h.workbench.searchAction(new NotesSearchPanel.Action(NotesSearchPanel.Kind.SCOPE, dev.tuink.notes.NoteGroups.Scope.all(), null, -1, Set.of()));
            assertTrue(h.workbench.search.state().stale()); assertNull(h.workbench.search.state().finished());
            h.pages();
            assertEquals(cursor, source.view().state().getCursor()); assertFalse(source.view().state().hasSelection());
            assertFalse(source.view().state().isDirty());
            h.workbench.searchAction(new NotesSearchPanel.Action(NotesSearchPanel.Kind.OPEN_HIT, dev.tuink.notes.NoteGroups.Scope.all(), hit, generation,
                Set.of(dev.tuink.notes.NoteGroups.Scope.all(), favorite)));
            assertTrue(h.host.opens.isEmpty());
            assertTrue(h.host.notices.stream().anyMatch(message -> message.contains("Search results changed")));
            assertEquals(raw("A", true) + " needle", Files.readString(path));
        }
    }

    @Test void physicalSourceIdentityMergesAnOutsideAliasAndExcludesAnEscapingVaultAlias() throws Exception {
        assumeTrue(Files.getFileStore(directory).supportsFileAttributeView("posix"));
        Path root = vault("aliases"), note = Files.writeString(root.resolve("notes/note.md"), raw("Canonical", false));
        Path alias = Files.createSymbolicLink(directory.resolve("outside-alias.md"), note);
        Path outside = Files.writeString(directory.resolve("outside.md"), raw("Outside", false));
        Path escaping = Files.createSymbolicLink(root.resolve("notes/escaping.md"), outside);
        try (var h = new Harness(root)) {
            h.drain(); var source = h.source(alias); h.drain();
            assertEquals(1, h.workbench.catalog.notes().size());
            assertEquals(source.document().documentId(), h.workbench.catalog.note(note).source().snapshot().documentId());
            assertEquals(note, h.host.activePath());
            h.workbench.properties(false); var request = h.host.opens.remove();
            assertEquals(note, request.path()); assertTrue(h.workbench.version(request, source));
            h.workbench.cancel(); h.source(escaping); h.drain();
            assertEquals(List.of(note), h.workbench.catalog.notes().stream().map(NotesCatalogController.Note::path).toList());
        }
    }

    @Test void anotherNotesFavoriteMembershipChangeRevokesAnAlreadyPreparedResultWithoutChangingItsSource() throws Exception {
        Path root = vault("membership-navigation");
        Path target = Files.writeString(root.resolve("notes/target.md"), raw("Target", true) + " needle");
        Path other = Files.writeString(root.resolve("notes/other.md"), raw("Other", false) + " needle");
        try (var h = new Harness(root)) {
            h.drain(); var source = h.source(target); h.drain(); h.favoriteSearch();
            var hit = h.workbench.search.state().hits().get(0); long generation = h.workbench.search.generation();
            var cursor = source.view().state().getCursor();
            h.workbench.searchAction(new NotesSearchPanel.Action(NotesSearchPanel.Kind.OPEN_HIT,
                new dev.tuink.notes.NoteGroups.Scope(dev.tuink.notes.NoteGroups.Group.FAVORITE, ""), hit, generation));
            h.admit(); assertFalse(h.pageJobs.isEmpty());
            Files.writeString(other, raw("Other", true) + " needle"); h.workbench.catalog.refresh(other);
            for (int turn = 0; turn < 20 && !h.workbench.catalog.note(other).metadata().favorited(); turn++) {
                if (!h.catalogJobs.isEmpty()) h.catalogJobs.remove().run();
                h.workbench.tick(h.now());
            }
            assertTrue(h.workbench.catalog.note(other).metadata().favorited());
            h.pages();
            assertEquals(cursor, source.view().state().getCursor());
            assertFalse(source.view().state().hasSelection()); assertFalse(source.view().state().isDirty());
        }
    }

    private Path vault(String name) throws Exception {
        Path root = Files.createDirectory(directory.resolve(name)).toRealPath();
        VaultConfiguration.create(new VaultConfiguration(root, "notes", "attachments", true), StorageOperation.untracked());
        return root;
    }
    private static String raw(String title, boolean favorite) { return "---\ntitle: '" + title + "'\nfavorited: " + favorite + "\n---\nBody"; }
    private static String text(TuiDocumentSession source) { return String.join("\n", source.document().snapshot().lines()); }
    private static NotesPanel.Action action(NotesPanel.Kind kind, Path path) { return new NotesPanel.Action(kind, path, dev.tuink.notes.NoteGroups.Scope.all()); }

    private static final class Harness implements AutoCloseable {
        final UiSessionState ui = new UiSessionState();
        final Queue<Runnable> catalogJobs = new ArrayDeque<>(), pageJobs = new ArrayDeque<>(), ioJobs = new ArrayDeque<>();
        final List<IOException> failures = new ArrayList<>();
        final DocumentIoController io = new DocumentIoController(ioJobs::add);
        final PagedTextController pages = new PagedTextController(() -> () -> true, failures::add, () -> {},
            () -> new DocumentIoController(pageJobs::add));
        final FakeHost host = new FakeHost();
        final Semaphore searchSignals = new Semaphore(0);
        final NotesWorkbench workbench;
        long clock = System.nanoTime();
        Harness(Path root) {
            ui.project.open(root);
            workbench = new NotesWorkbench(ui, io, pages, host, new NotesCatalogController(() -> {}, catalogJobs::add), new NotesSearchController(searchSignals::release));
            workbench.openProject(root);
        }
        long now() { return clock += TimeUnit.SECONDS.toNanos(2); }
        TuiDocumentSession source(Path path) throws IOException {
            var resource = JvmDocumentStorage.resource(path);
            var source = TuiDocumentSession.create(new EditorClipboard()).openPrepared(resource.storage().load(resource, DocumentOpenMode.DETECT, false));
            host.sources.add(source); if (host.active == null) host.active = source; return source;
        }
        void admit() throws IOException {
            var request = host.opens.remove();
            var source = host.sources.stream().filter(value -> {
                var binding = value.document().binding(); Path physical = JvmDocumentStorage.boundPhysicalPath(binding);
                return request.path().equals(physical == null ? JvmDocumentStorage.pathOf(binding.resource()) : physical);
            }).findFirst().orElse(null);
            if (source == null) source = source(request.path());
            workbench.opened(request, source);
        }
        void pages() {
            for (int turn = 0; turn < 10 && (!pageJobs.isEmpty() || pages.busy()); turn++) {
                if (!pageJobs.isEmpty()) pageJobs.remove().run(); pages.collect();
            }
            assertFalse(pages.busy()); assertTrue(failures.isEmpty(), failures.toString());
        }
        void drain() {
            for (int turn = 0; turn < 30; turn++) {
                if (!catalogJobs.isEmpty()) catalogJobs.remove().run();
                if (!ioJobs.isEmpty()) ioJobs.remove().run(); io.collect();
                pages(); workbench.tick(now());
                if (!workbench.catalog.busy() && !io.busy() && !pages.busy() && catalogJobs.isEmpty()) return;
            }
            fail("Deterministic Notes workflow did not drain");
        }
        void favoriteSearch() throws InterruptedException {
            var scope = new dev.tuink.notes.NoteGroups.Scope(dev.tuink.notes.NoteGroups.Group.FAVORITE, "");
            workbench.searchAction(new NotesSearchPanel.Action(NotesSearchPanel.Kind.SCOPE, scope, null, -1));
            ui.sidebar.notesSearch.query().set("needle");
            workbench.searchAction(new NotesSearchPanel.Action(NotesSearchPanel.Kind.CHANGED, scope, null, -1));
            workbench.searchAction(new NotesSearchPanel.Action(NotesSearchPanel.Kind.REQUEST, scope, null, -1));
            awaitSearch();
        }
        void scopedSearch(Set<dev.tuink.notes.NoteGroups.Scope> scopes, String query) throws InterruptedException {
            workbench.searchAction(new NotesSearchPanel.Action(NotesSearchPanel.Kind.SCOPE, dev.tuink.notes.NoteGroups.Scope.all(), null, -1, scopes));
            ui.sidebar.notesSearch.query().set(query); workbench.searchChanged();
            workbench.searchAction(new NotesSearchPanel.Action(NotesSearchPanel.Kind.REQUEST, dev.tuink.notes.NoteGroups.Scope.all(), null, -1, scopes));
            awaitSearch();
        }
        void awaitSearch() throws InterruptedException {
            for (int turn = 0; turn < 20; turn++) {
                workbench.tick(now());
                var state = workbench.search.state();
                if (state.finished() != null && !state.pending() && !state.running()) return;
                assertTrue(searchSignals.tryAcquire(5, TimeUnit.SECONDS), "Notes search worker did not announce a result");
            }
            fail("Notes search did not finish");
        }
        @Override public void close() { workbench.close(); pages.close(); io.close(); ui.sidebar.close(); }
    }
    private static final class FakeHost implements NotesWorkbench.Host {
        final List<TuiDocumentSession> sources = new ArrayList<>();
        final Queue<NotesWorkbench.OpenRequest> opens = new ArrayDeque<>();
        final List<String> notices = new ArrayList<>();
        TuiDocumentSession active;
        @Override public List<TuiDocumentSession> sources() { return List.copyOf(sources); }
        @Override public TuiDocumentSession activeSource() { return active; }
        @Override public boolean owns(TuiDocumentSession source) { return sources.contains(source); }
        @Override public void open(NotesWorkbench.OpenRequest request) { opens.add(request); }
        @Override public void modal(boolean visible) {}
        @Override public void focus(TuiDocumentSession source) { active = source; }
        @Override public void notice(String text, boolean error) { notices.add(text); }
        @Override public List<FileOperationWorkflow.Binding> bindings() { return sources.stream().map(source -> new FileOperationWorkflow.Binding(source.document(), source.document().binding())).toList(); }
        @Override public void fileReceipt(FileOperationWorkflow.Outcome outcome) {
            for (var update : outcome.bindings()) update.binding().subject().relocateResource(update.binding().expected(), update.replacement());
        }
        @Override public void invalidate() {}
    }
}
