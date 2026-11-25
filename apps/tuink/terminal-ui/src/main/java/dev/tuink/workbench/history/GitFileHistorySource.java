package dev.tuink.workbench.history;

import dev.tuink.core.DocumentCodec;
import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.storage.AmbiguousDocumentEncodingException;
import dev.tuink.editor.storage.ContentFingerprint;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.project.git.RepositoryFileHistory;
import dev.tuink.project.git.RepositoryService;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.function.BooleanSupplier;

/** Read-only Git provider. History comparison itself knows no Git request or object format. */
public final class GitFileHistorySource {
    private final RepositoryService repository;
    public GitFileHistorySource(RepositoryService repository) { this.repository = repository; }
    private static FileVersion.Key key(RepositoryFileHistory.EntryRequest request, String commit, boolean previous) {
        var path = previous ? request.entry().change().beforePath() : request.entry().change().afterPath();
        if (path == null) path = request.entry().change().path();
        return new FileVersion.Key(FileVersion.Origin.GIT, request.target().context().location().gitDirectory(),
            commit + ":" + HexFormat.of().formatHex(path.bytes()));
    }
    public FileVersion version(RepositoryFileHistory.EntryRequest request, DocumentOpenMode fallback) {
        var commit = request.entry().commit();
        FileVersion.Key parent = commit.parents().isEmpty() ? null : key(request, commit.parents().getFirst(), true);
        Instant time;
        try { time = OffsetDateTime.parse(commit.authoredAt()).toInstant(); } catch (java.time.DateTimeException unknown) { time = null; }
        return new FileVersion(key(request, commit.objectId(), false), "Commit @" + commit.objectId().substring(0, 7), time,
            new GitContent(request, false, fallback), null, parent);
    }
    public FileVersion withDecoder(FileVersion selected, DocumentOpenMode mode) {
        if (!(selected.content() instanceof GitContent source)) throw new IllegalArgumentException("Expected a Git version");
        return new FileVersion(selected.key(), selected.label(), selected.createdAt(),
            new GitContent(source.request, source.previous, mode), selected.previousSave(), selected.derivedFrom());
    }
    public FileVersion previous(FileVersion selected) {
        if (!(selected.content() instanceof GitContent source)) throw new IllegalArgumentException("Expected a Git version");
        var parents = source.request.entry().commit().parents();
        String parent = parents.isEmpty() ? "" : parents.getFirst();
        return new FileVersion(key(source.request, parent.isEmpty() ? "empty:" + source.request.entry().commit().objectId() : parent, true),
            parent.isEmpty() ? "Empty file" : "Parent @" + parent.substring(0, 7), null,
            new GitContent(source.request, true, source.fallback), null, null);
    }
    public record RestoreTarget(dev.tuink.project.git.RepositoryComparison.Request file,String objectId,String mode) {}
    public dev.tuink.project.git.RepositoryRefs.Target inspectTarget(FileVersion selected) {
        if(!(selected.content() instanceof GitContent source))return null;
        var commit=source.request.entry().commit();var context=source.request.target().context();
        String oid=source.previous?commit.parents().isEmpty()?"":commit.parents().getFirst():commit.objectId();
        return oid.isEmpty()?null:new dev.tuink.project.git.RepositoryRefs.Target(context.location(),context.head(),"",oid,oid);
    }
    /** The immutable Git authority behind an event; local checkpoints deliberately have none. */
    public RestoreTarget restoreTarget(FileVersion selected) {
        if(!(selected.content() instanceof GitContent source))return null;
        var change=source.request.entry().change();var context=source.request.target().context();
        String oid=source.previous?change.beforeObject():change.afterObject(),mode=source.previous?change.beforeMode():change.afterMode();
        if(!mode.matches("100(?:644|755)")||!oid.matches("[0-9a-f]{40}|[0-9a-f]{64}"))return null;
        var entry=new dev.tuink.project.git.RepositorySnapshot.Entry(change.path(),null,dev.tuink.project.git.RepositorySnapshot.Change.NONE,
            dev.tuink.project.git.RepositorySnapshot.Change.NONE,false,dev.tuink.project.git.RepositorySnapshot.Submodule.NONE);
        return new RestoreTarget(new dev.tuink.project.git.RepositoryComparison.Request(context.location(),context.head(),entry,
            dev.tuink.project.git.RepositoryComparison.Kind.UNSTAGED),oid,mode);
    }
    private final class GitContent implements FileVersion.ContentSource {
        private final RepositoryFileHistory.EntryRequest request;
        private final boolean previous;
        private final DocumentOpenMode fallback;
        GitContent(RepositoryFileHistory.EntryRequest request, boolean previous, DocumentOpenMode fallback) {
            this.request = request; this.previous = previous; this.fallback = fallback;
        }
        @Override public FileVersion.Content read(BooleanSupplier cancelled) throws IOException {
            var result = repository.fileHistoryContent(new RepositoryFileHistory.ContentRequest(request, previous), cancelled);
            if (result instanceof RepositoryFileHistory.Failure failure) throw new IOException(failure.message());
            if (!(result instanceof RepositoryFileHistory.ContentReady ready)) throw new InterruptedIOException("File comparison cancelled");
            byte[] bytes = ready.content().bytes();
            boolean utf16Bom = bytes.length >= 2 && (bytes[0] == (byte) 0xff && bytes[1] == (byte) 0xfe || bytes[0] == (byte) 0xfe && bytes[1] == (byte) 0xff);
            if (!utf16Bom && fallback != DocumentOpenMode.UTF_16LE && fallback != DocumentOpenMode.UTF_16BE)
                for (byte value : bytes) if (value == 0) throw new IOException("Binary historical content: text comparison is unavailable");
            if (cancelled.getAsBoolean()) throw new InterruptedIOException("File comparison cancelled");
            var limits = new DocumentCodec.LoadLimits(FileVersionComparison.MAX_TEXT, 32L * 1024 * 1024);
            DocumentCodec.DecodedContent decoded;
            try { decoded = DocumentCodec.read(new ByteArrayInputStream(bytes), DocumentOpenMode.DETECT, limits, ready.content().label()); }
            catch (AmbiguousDocumentEncodingException ambiguous) {
                if (fallback == DocumentOpenMode.DETECT || fallback == DocumentOpenMode.UTF_8) throw ambiguous;
                decoded = DocumentCodec.read(new ByteArrayInputStream(bytes), fallback, limits, ready.content().label());
            }
            if (cancelled.getAsBoolean()) throw new InterruptedIOException("File comparison cancelled");
            return new FileVersion.Content(ImmutableLineSources.fromStringBacked(decoded.lines()), decoded.metadata(),
                new ContentFingerprint(decoded.fingerprint().sha256(), decoded.fingerprint().byteSize()));
        }
        @Override public void validate(BooleanSupplier cancelled) throws IOException {
            if (!repository.fileHistoryCurrent(request, cancelled)) throw new IOException("HEAD changed or history is unavailable; refresh file history");
        }
    }
}
