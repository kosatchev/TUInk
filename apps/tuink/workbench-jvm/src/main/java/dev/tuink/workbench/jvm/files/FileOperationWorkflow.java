package dev.tuink.workbench.jvm.files;

import dev.tuink.editor.session.document.DocumentSaveSubject;
import dev.tuink.editor.storage.ResourceBinding;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import dev.tuiframe.explorer.file.ExplorerFileService;
import dev.tuiframe.explorer.file.ExplorerOperations;
import java.util.concurrent.Callable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Worker-side durable file receipts and document relocation; independent of any file browser. */
public final class FileOperationWorkflow {
    private FileOperationWorkflow() {}
    public record Binding(DocumentSaveSubject subject, ResourceBinding expected) {}
    public record Relocated(Binding binding, ResourceBinding replacement) {}
    public record Outcome(ExplorerFileService.Result result, List<Relocated> bindings,
        ExplorerOperations operations, String historyAction) {}

    /** Owner-only application: a receipt can update only the exact binding captured before mutation. */
    public static List<Relocated> accept(Outcome outcome) {
        var accepted = new ArrayList<Relocated>();
        for (var update : outcome.bindings())
            if (update.binding().subject().relocateResource(update.binding().expected(), update.replacement())) accepted.add(update);
        return List.copyOf(accepted);
    }

    public static Outcome reconcile(ExplorerOperations operations, Path source, Callable<ExplorerFileService.Result> mutation,
        List<Binding> captured, String historyAction) throws Exception {
        Path physicalSource = null;
        if (source != null && !Files.isSymbolicLink(source)) {
            try { physicalSource = source.toRealPath(); } catch (IOException ignored) { /* Receipt reports source loss. */ }
        }
        var result = mutation.call();
        ArrayList<Relocated> updates = new ArrayList<>();
        Path destinationPhysical = null;
        if (result.action().relocates() && result.destinationPublished()) {
            try { destinationPhysical = result.destination().toRealPath(); }
            catch (IOException unavailable) { destinationPhysical = result.destination().toAbsolutePath().normalize(); }
        }
        if (result.action().relocates() || result.action().removes())
            for (Binding binding : captured) {
            Path spelling = JvmDocumentStorage.pathOf(binding.expected().resource());
            Path physical = JvmDocumentStorage.boundPhysicalPath(binding.expected());
            Path relative = null, previous = null;
            if (spelling != null && spelling.toAbsolutePath().normalize().startsWith(source)) {
                previous = spelling; relative = source.relativize(spelling.toAbsolutePath().normalize());
            } else if (physicalSource != null && physical != null && physical.startsWith(physicalSource)) {
                previous = physical; relative = physicalSource.relativize(physical);
            }
            boolean confirmedRemoved = (result.action().removes() || result.action().relocates() && result.destinationPublished()) && (previous != null
                && result.removedPaths().stream().anyMatch(previous.toAbsolutePath().normalize()::startsWith)
                || physical != null && result.removedPaths().stream().anyMatch(physical::startsWith));
            if (previous == null || !confirmedRemoved && !(result.action().relocates() && result.succeeded())
                && !Files.notExists(previous, LinkOption.NOFOLLOW_LINKS)
                && (physical == null || !Files.notExists(physical, LinkOption.NOFOLLOW_LINKS))) continue;
            if (result.action().removes()) updates.add(new Relocated(binding, ResourceBinding.unbound()));
            else if (result.destinationPublished()) {
                Path next = result.destination().resolve(relative);
                if (physical != null) {
                    Path expectedPhysical = physicalSource != null && physical.startsWith(physicalSource)
                        ? destinationPhysical.resolve(physicalSource.relativize(physical)) : physical;
                    Path nextPhysical;
                    try { nextPhysical = next.toRealPath(); } catch (IOException unavailable) { nextPhysical = null; }
                    // Relative links inside a moved directory can also retarget.
                    // Follow the opened physical document, preserving its fingerprint.
                    if (!expectedPhysical.equals(nextPhysical)) next = expectedPhysical;
                }
                updates.add(new Relocated(binding, JvmDocumentStorage.relocatedBinding(binding.expected(), next)));
            }
        }
        return new Outcome(result, List.copyOf(updates), operations, historyAction);
    }

}
