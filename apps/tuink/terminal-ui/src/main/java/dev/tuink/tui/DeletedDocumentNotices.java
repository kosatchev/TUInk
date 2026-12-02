package dev.tuink.tui;

import dev.tuiframe.widget.NoticeBanner;
import dev.tuiframe.explorer.ui.PathPresentation;
import dev.tuink.editor.document.DocumentId;
import dev.tuink.workbench.presentation.ResourceLosses;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/** Terminal banners for shared, document-owned resource loss events. */
final class DeletedDocumentNotices {
    private final ResourceLosses<Path> losses = new ResourceLosses<>();
    private final Map<Object, NoticeBanner> banners = new HashMap<>();
    void show(DocumentId document, Path path, String reason) {
        losses.show(document, path.toAbsolutePath().normalize(), reason); prune();
    }
    boolean visible(DocumentId document) { return losses.visible(document); }
    boolean hasUnsavedRemoval(DocumentId document) { return losses.hasUnsavedRemoval(document); }
    NoticeBanner banner(DocumentId document) {
        var event = losses.event(document);
        if (event == null || event.dismissed()) return null;
        return banners.computeIfAbsent(event.scopeId(), ignored -> new NoticeBanner(event.reason() + ": "
            + PathPresentation.full(event.resource()) + ". Text is kept as a draft.", NoticeBanner.Severity.WARNING));
    }
    Path originalPath(DocumentId document) { var event = losses.event(document); return event == null ? null : event.resource(); }
    Object scopeId(DocumentId document) { return losses.event(document).scopeId(); }
    void dismiss(DocumentId document) { losses.dismiss(document); }
    void saved(DocumentId document) { losses.saved(document); prune(); }
    void retain(Set<DocumentId> documents) { losses.retain(documents); prune(); }
    private void prune() { banners.keySet().retainAll(losses.scopeIds()); }
}
