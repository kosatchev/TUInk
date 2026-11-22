package dev.tuink.tui;

import dev.tuiframe.widget.NoticeBanner;
import dev.tuink.project.git.RepositoryDeletedFile;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

/** A missing file is an immutable Git view, never an unsaved draft or an implicit save target. */
final class DeletedGitFileTab extends GitFileTab {
    static final NoticeBanner.Action RESTORE = new NoticeBanner.Action("restore-deleted-file", "Restore");
    final RepositoryDeletedFile.Content saved;
    final Object noticeScope = new Object();
    boolean restoring, restored;

    DeletedGitFileTab(RepositoryDeletedFile.Content saved, long generation, Consumer<String> copy) {
        super(List.of(), saved.lines(), saved.notice(), generation, copy); this.saved = saved;
    }
    NoticeBanner banner() {
        return restored ? null : new NoticeBanner(restoring ? "Restoring deleted file…" :
            "File deleted · read only · File → Restore.",
            NoticeBanner.Severity.WARNING, List.of(RESTORE));
    }
    @Override public String qualifier() { return (restored ? "Version" : "Deleted") + " · " + saved.source().label(); }
    @Override public Path captionPath() {
        String root = saved.request().location().workTree();
        return GitTreeDecorations.resolve(root.endsWith("/") ? root : root + "/", saved.request().entry().path());
    }
    @Override String status() {
        return qualifier() + " · read only · " + saved.request().entry().path().label() + " · " + positionStatus() + " · Ctrl+F Find · Ctrl+C Copy";
    }
}
