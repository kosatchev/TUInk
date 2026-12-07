package dev.tuink.workbench.jvm.files;

import dev.tuink.editor.session.document.DocumentSaveSubject;
import dev.tuink.editor.session.document.EditorDocumentSession;
import dev.tuink.editor.storage.PreparedExternalDocument;
import dev.tuink.editor.storage.ResourceBinding;
import dev.tuink.editor.storage.SaveDisposition;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import dev.tuiframe.explorer.file.ExplorerFileService;
import dev.tuiframe.explorer.file.ExplorerOperations;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;

/** Worker-side durable file receipts and document relocation; independent of any file browser. */
public final class FileOperationWorkflow {
    private FileOperationWorkflow() {}
    /** A reader can follow a file even when there is no editable version to rebind. */
    public record Binding(DocumentSaveSubject subject, ResourceBinding expected, FollowedFile followed) {
        public Binding(DocumentSaveSubject subject, ResourceBinding expected) { this(subject, expected, null); }

        ResourceBinding location() {
            return expected.resource() == null && followed != null
                ? new ResourceBinding(followed.resource(), SaveDisposition.REPLACE_EXISTING, null) : expected;
        }

        PreparedExternalDocument prepareRemoval() {
            if (followed == null || expected.resource() == null || !(subject instanceof EditorDocumentSession editor)
                || editor.io().busy()) return null;
            return editor.prepareExternal(expected);
        }
    }
    public record Relocated(Binding binding, ResourceBinding replacement, FollowedFile.Removal removal) {
        boolean accept() {
            var subject = binding.subject();
            if (!binding.expected().equals(subject.binding())) return false;
            if (binding.expected().resource() == null) return binding.followed() != null;
            if (removal != null && subject instanceof EditorDocumentSession editor) removal.publish(editor);
            return subject.relocateResource(subject.binding(), replacement);
        }
    }
    public record Outcome(ExplorerFileService.Result result, List<Relocated> bindings,
        ExplorerOperations operations, String historyAction) {}

    /** Owner-only application: a receipt can update only the exact binding captured before mutation. */
    public static List<Relocated> accept(Outcome outcome) {
        var accepted = new ArrayList<Relocated>();
        for (var update : outcome.bindings()) if (update.accept()) accepted.add(update);
        return List.copyOf(accepted);
    }

    /** Capture editor state on the owner. Only a removal reads the affected logs before changing the filesystem. */
    public static Callable<Outcome> prepare(ExplorerOperations operations, ExplorerFileService.Action action, Path source,
        Callable<ExplorerFileService.Result> mutation, List<Binding> captured, String historyAction) {
        if (!action.removes() && !action.relocates())
            return () -> new Outcome(mutation.call(), List.of(), operations, historyAction);
        var inputs = captured.stream().map(binding ->
            new Input(binding, action.removes() ? binding.prepareRemoval() : null)).toList();
        return () -> reconcile(operations, action, source, mutation, inputs, historyAction);
    }

    private record Input(Binding binding, PreparedExternalDocument removal) {}

    private static Outcome reconcile(ExplorerOperations operations, ExplorerFileService.Action action, Path source,
        Callable<ExplorerFileService.Result> mutation, List<Input> inputs, String historyAction) throws Exception {
        Path physicalSource = null;
        if (source != null && !Files.isSymbolicLink(source)) {
            try { physicalSource = source.toRealPath(); } catch (IOException ignored) { /* Receipt reports source loss. */ }
        }
        var matches = new ArrayList<Match>();
        for (Input input : inputs) {
            var binding = input.binding();
            ResourceBinding location = binding.location();
            Path spelling = JvmDocumentStorage.pathOf(location.resource());
            Path physical = JvmDocumentStorage.boundPhysicalPath(location);
            Path relative, previous;
            if (source != null && spelling != null && spelling.toAbsolutePath().normalize().startsWith(source)) {
                previous = spelling;
                relative = source.relativize(spelling.toAbsolutePath().normalize());
            } else if (physicalSource != null && physical != null && physical.startsWith(physicalSource)) {
                previous = physical;
                relative = physicalSource.relativize(physical);
            } else continue;
            var removal = action.removes() && binding.followed() != null
                ? binding.followed().prepareRemoval(input.removal()) : null;
            matches.add(new Match(binding, location, physical, relative, previous, removal));
        }
        var result = mutation.call();
        ArrayList<Relocated> updates = new ArrayList<>();
        Path destinationPhysical = null;
        if (result.action().relocates() && result.destinationPublished()) {
            try { destinationPhysical = result.destination().toRealPath(); }
            catch (IOException unavailable) { destinationPhysical = result.destination().toAbsolutePath().normalize(); }
        }
        for (var match : matches) {
            var binding = match.binding();
            var physical = match.physical();
            var previous = match.previous();
            boolean confirmedRemoved = result.removedPaths().stream().anyMatch(previous.toAbsolutePath().normalize()::startsWith)
                || physical != null && result.removedPaths().stream().anyMatch(physical::startsWith);
            if (!confirmedRemoved && !(result.action().relocates() && result.succeeded())
                && !Files.notExists(previous, LinkOption.NOFOLLOW_LINKS)
                && (physical == null || !Files.notExists(physical, LinkOption.NOFOLLOW_LINKS))) continue;
            if (result.action().removes()) updates.add(new Relocated(binding, ResourceBinding.unbound(), match.removal()));
            else if (result.action().relocates() && result.destinationPublished()) {
                Path next = result.destination().resolve(match.relative());
                if (physical != null) {
                    Path expectedPhysical = physicalSource != null && physical.startsWith(physicalSource)
                        ? destinationPhysical.resolve(physicalSource.relativize(physical)) : physical;
                    Path nextPhysical;
                    try { nextPhysical = next.toRealPath(); } catch (IOException unavailable) { nextPhysical = null; }
                    // Relative links inside a moved directory can also retarget.
                    // Follow the opened physical document, preserving its fingerprint.
                    if (!expectedPhysical.equals(nextPhysical)) next = expectedPhysical;
                }
                updates.add(new Relocated(binding, JvmDocumentStorage.relocatedBinding(match.location(), next), null));
            }
        }
        return new Outcome(result, List.copyOf(updates), operations, historyAction);
    }

    private record Match(Binding binding, ResourceBinding location, Path physical, Path relative, Path previous,
                         FollowedFile.Removal removal) {}
}
