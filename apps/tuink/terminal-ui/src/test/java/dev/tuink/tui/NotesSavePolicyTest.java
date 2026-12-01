package dev.tuink.tui;

import static dev.tuink.tui.SaveWorkflowTestSupport.finish;
import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.core.Position;
import dev.tuink.editor.document.PreparedTextRead;
import dev.tuink.editor.document.TextReadPendingException;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuink.tui.flow.SaveAsSuggestionStore;
import dev.tuink.tui.flow.UiModalState;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NotesSavePolicyTest {
    @TempDir Path directory;
    private static final String OLD = "2020-01-26T11:00:40.328Z";
    private static final Instant NOW = Instant.parse("2026-11-13T10:11:12.123Z");

    @Test void cleanAndIneligibleDocumentsDoNotCaptureTimeReadTextOrAddMetadata() throws Exception {
        try (var window = new EditorWindowFixture(directory, "note.md", false, List.of("# Body"))) {
            AtomicInteger clocks = new AtomicInteger();
            var session = window.active().documentSession();
            var policy = policy(window, new ArrayList<>(), clocks);
            policy.beginIntent("clean");
            policy.prepare(session);
            assertEquals(0, clocks.get());
            assertEquals(List.of("# Body"), session.view().model().snapshotLines());
            assertFalse(session.document().undo(), "A clean Save adds no empty date edit");

            append(session, " draft");
            var ineligible = new NotesSavePolicy(ignored -> false, ignored -> window.document,
                ignored -> fail("No warning expected"), () -> { clocks.incrementAndGet(); return NOW; });
            ineligible.beginIntent(); ineligible.prepare(session);
            assertEquals(0, clocks.get());
            assertEquals(List.of("# Body draft"), session.view().model().snapshotLines());
        }
    }

    @Test void oneIntentPreparesOneDateBeforeIoAndReplayKeepsItsWork() throws Exception {
        try (var window = note()) {
            var session = window.active().documentSession();
            append(session, " draft");
            String before = text(session);
            AtomicInteger clocks = new AtomicInteger();
            var policy = policy(window, new ArrayList<>(), clocks);
            policy.beginIntent("save-input");
            PreparedTextRead work = assertThrows(TextReadPendingException.class, () -> policy.prepare(session)).work();
            assertEquals(before, text(session), "Capturing preparation must not change the owner document");
            assertFalse(session.document().io().busy(), "Save cannot begin before its date edit is prepared");
            policy.beginIntent("save-input");
            assertSame(work, assertThrows(TextReadPendingException.class, () -> policy.prepare(session)).work());
            readOnWorker(work);
            policy.prepare(session);
            assertEquals(before.replace(OLD, NOW.toString()).replace("'" + NOW + "'", "\"" + NOW + "\""), text(session));
            long revision = session.view().model().revision();
            policy.prepare(session);
            assertEquals(revision, session.view().model().revision(), "Inspection/encoding continuations do not add the date twice");
            assertEquals(1, clocks.get());
            assertEquals(before, Files.readString(window.document) + " draft", "Preparing is not a physical save");
        }
    }

    @Test void aStalePreparedSnapshotCannotChangeTheNewerDocumentOrStartSave() throws Exception {
        try (var window = note()) {
            var session = window.active().documentSession();
            append(session, " first");
            var policy = policy(window, new ArrayList<>(), new AtomicInteger());
            policy.beginIntent();
            PreparedTextRead work = assertThrows(TextReadPendingException.class, () -> policy.prepare(session)).work();
            readOnWorker(work);
            append(session, " second");
            String current = text(session);
            assertThrows(IOException.class, () -> policy.prepare(session));
            assertEquals(current, text(session));
            assertFalse(session.document().io().busy());
            policy.beginIntent(); prepare(policy, session);
            assertTrue(text(session).endsWith("body first second"));
            assertTrue(text(session).contains(NOW.toString()));
        }
    }

    @Test void sameMillisecondAddsNoDateUndoEntry() throws Exception {
        try (var window = new EditorWindowFixture(directory, "note.md", false,
            List.of("---", "modified: '" + NOW + "'", "---", "body"))) {
            var session = window.active().documentSession();
            append(session, " draft");
            long revision = session.view().model().revision();
            var policy = policy(window, new ArrayList<>(), new AtomicInteger());
            policy.beginIntent(); prepare(policy, session);
            assertEquals(revision, session.view().model().revision());
            assertTrue(session.document().undo());
            assertTrue(text(session).endsWith("body"), "The only Undo entry remains the text edit");
            assertTrue(text(session).contains(NOW.toString()));
        }
    }

    @Test void invalidYamlWarnsOnceAndStillUsesTheNormalRawSaveProtocol() throws Exception {
        try (var window = new EditorWindowFixture(directory, "note.md", false,
            List.of("---", "title: [broken", "---", "body"))) {
            var session = window.active().documentSession();
            append(session, " draft");
            String raw = text(session);
            var notices = new ArrayList<String>();
            var policy = policy(window, notices, new AtomicInteger());
            policy.beginIntent(); prepare(policy, session); policy.prepare(session);
            assertEquals(1, notices.size());
            assertTrue(notices.get(0).contains("raw Save"));
            assertEquals(raw, text(session));
            var context = context(session).withPrepareSave(policy);
            var saved = finish(context, SaveWorkflow.saveCurrent(context));
            assertEquals(SaveWorkflow.NoticeKind.SUCCESS, saved.notice().kind());
            assertEquals(raw, Files.readString(window.document));
            assertFalse(session.document().status().dirty());
        }
    }

    @Test void unsupportedMappingsAndARejectedPatchStillAllowRawSaveWithoutMetadataLoss() throws Exception {
        for (var metadata : List.of(List.of("# metadata comment", "{title: Old, tags: [keep], custom: valuable}"),
                List.of("  title: Old", "  custom: valuable"))) {
            var lines = new ArrayList<String>(); lines.add("---"); lines.addAll(metadata); lines.addAll(List.of("---", "body"));
            try (var window = new EditorWindowFixture(directory, "guarded.md", false, lines)) {
                var session = window.active().documentSession(); append(session, " draft");
                String original = text(session); var notices = new ArrayList<String>();
                var policy = policy(window, notices, new AtomicInteger()); policy.beginIntent();
                prepare(policy, session); policy.prepare(session);
                assertEquals(1, notices.size()); assertTrue(notices.getFirst().contains("raw Save"));
                assertEquals(original, text(session));
                var context = context(session).withPrepareSave(policy);
                assertEquals(SaveWorkflow.NoticeKind.SUCCESS, finish(context, SaveWorkflow.saveCurrent(context)).notice().kind());
                assertEquals(original, Files.readString(window.document));
            }
        }
    }

    @Test void successfulSaveKeepsTheDateInItsOwnUndoEntryAndANewIntentCanSetItAgain() throws Exception {
        try (var window = note()) {
            var session = window.active().documentSession();
            append(session, " draft");
            AtomicInteger clocks = new AtomicInteger();
            var policy = new NotesSavePolicy(ignored -> true, ignored -> window.document, ignored -> fail(),
                () -> NOW.plusSeconds(clocks.getAndIncrement()));
            policy.beginIntent(); prepare(policy, session);
            var context = context(session).withPrepareSave(policy);
            finish(context, SaveWorkflow.saveCurrent(context));
            assertFalse(session.document().status().dirty());
            assertTrue(session.document().undo());
            assertTrue(session.document().status().dirty());
            assertTrue(text(session).contains(OLD));
            assertTrue(text(session).endsWith("body draft"), "Undo of the date must retain the previous text edit");
            assertTrue(Files.readString(window.document).contains(NOW.toString()));

            policy.beginIntent(); prepare(policy, session);
            assertEquals(2, clocks.get());
            assertTrue(text(session).contains(NOW.plusSeconds(1).toString()));
        }
    }

    @Test void failedOrCancelledSaveKeepsDateTextAndRecoveryWithoutRepeatingPreparation() throws Exception {
        try (var window = note()) {
            var session = window.active().documentSession();
            append(session, " draft");
            AtomicInteger clocks = new AtomicInteger();
            var policy = policy(window, new ArrayList<>(), clocks);
            policy.beginIntent(); prepare(policy, session);
            String prepared = text(session);
            var context = context(session).withPrepareSave(policy);
            var request = SaveWorkflow.saveCurrent(context).pendingSave();
            assertNotNull(request);
            SaveWorkflow.complete(context, request, null, new IOException("synthetic write failure before publication"));
            assertEquals(prepared, text(session));
            assertTrue(session.document().status().dirty());
            assertEquals(session.view().model().snapshotLines(), session.view().engine().captureRecoverySnapshot().lines());

            var inspecting = SaveWorkflow.saveAsInput(context, TuinkCommand.EDIT_INSERT_NEWLINE,
                UiModalState.saveAs(), directory.resolve("copy.md").toString()).pendingSave();
            assertNotNull(inspecting);
            session.document().io().cancel(inspecting.operation());
            assertEquals(prepared, text(session));
            assertTrue(session.document().status().dirty());
            assertEquals(1, clocks.get());
        }
    }

    @Test void saveWorkflowRetainsItsHookWhenSelectingAnotherViewAndDoesNotRepeatItForOverwriteInspection() throws Exception {
        try (var first = new EditorWindowFixture(directory.resolve("first"), "a.md", false, List.of("first"));
             var second = new EditorWindowFixture(directory.resolve("second"), "b.md", false, List.of("second"))) {
            var owner = second.active().documentSession();
            append(owner, " draft");
            Files.writeString(second.document, "external");
            var prepared = new ArrayList<TuiDocumentSession>();
            SaveWorkflow.Context context = new SaveWorkflow.Context(
                List.of(first.active().documentSession(), owner), 0, new SaveAsSuggestionStore())
                .withPrepareSave(prepared::add).at(1);
            var inspected = finish(context, SaveWorkflow.saveCurrent(context));
            assertTrue(inspected.modalState().isSaveOverwriteConfirm());
            assertNotNull(inspected.overwriteApproval());
            assertEquals(List.of(owner), prepared, "External overwrite inspection must not prepare another date");
            owner.document().io().cancel(inspected.overwriteApproval().inspection());
        }
    }

    private EditorWindowFixture note() throws IOException {
        return new EditorWindowFixture(directory, "note.md", false,
            List.of("---", "custom: {text: '🙂'}", "modified: '" + OLD + "'", "---", "body"));
    }
    private static NotesSavePolicy policy(EditorWindowFixture window, List<String> notices, AtomicInteger clocks) {
        return new NotesSavePolicy(ignored -> true, ignored -> window.document, notices::add,
            () -> { clocks.incrementAndGet(); return NOW; });
    }
    private static SaveWorkflow.Context context(TuiDocumentSession session) {
        return new SaveWorkflow.Context(List.of(session), 0, new SaveAsSuggestionStore());
    }
    private static void append(TuiDocumentSession session, String text) {
        var tab = session.view();
        int last = tab.model().lineCount() - 1;
        Position end = new Position(last, tab.model().getLine(last).length());
        tab.engine().restoreSelection(end, end);
        tab.engine().insertInput(text);
    }
    private static String text(TuiDocumentSession session) { return String.join("\n", session.view().model().snapshotLines()); }
    private static void prepare(NotesSavePolicy policy, TuiDocumentSession session) throws Exception {
        PreparedTextRead work = assertThrows(TextReadPendingException.class, () -> policy.prepare(session)).work();
        readOnWorker(work); policy.prepare(session);
    }
    private static void readOnWorker(PreparedTextRead work) throws Exception {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            try { work.read(StorageOperation.untracked()); }
            catch (Throwable problem) { failure.set(problem); }
        }, "test-notes-date-reader");
        worker.start(); worker.join(5_000);
        assertFalse(worker.isAlive(), "Metadata preparation did not finish");
        if (failure.get() != null) throw new AssertionError("Metadata preparation failed", failure.get());
    }
}
