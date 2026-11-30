package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.document.TextReadOperation;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.notes.NoteDocument;
import dev.tuink.notes.NoteGroups;
import dev.tuink.notes.NoteMetadata;
import dev.tuink.notes.NotesSearch;
import dev.tuink.notes.jvm.VaultConfiguration;
import dev.tuink.notes.jvm.VaultScanner;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Executor;
import java.util.concurrent.FutureTask;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** Window-owned detached catalog. Workers see immutable Sources, never sessions or terminal widgets. */
final class NotesCatalogController implements AutoCloseable {
    private static final long DEBOUNCE = TimeUnit.MILLISECONDS.toNanos(200);
    private static final int MAX_TEXT = 32 * 1024 * 1024;
    record Version(DocumentId documentId, long revision, long stateRevision) {}
    record Source(Path path, DocumentSnapshot snapshot, boolean dirty, long stateRevision,
                  long metadataBaseRevision, int firstChangedLine) {
        Source { path = path.toAbsolutePath().normalize(); Objects.requireNonNull(snapshot); }
        Source(Path path, DocumentSnapshot snapshot, boolean dirty, long stateRevision) { this(path, snapshot, dirty, stateRevision, -1, 0); }
        Source(Path path, DocumentSnapshot snapshot, boolean dirty) { this(path, snapshot, dirty, snapshot.revision()); }
        Version version() { return new Version(snapshot.documentId(), snapshot.revision(), stateRevision); }
    }
    record Note(Path path, NoteMetadata metadata, String title, int bodyStart, List<String> warnings,
                Instant fileModified, Source source, VaultScanner.Entry disk) {
        Note { warnings = List.copyOf(warnings); }
        Object version() { return source == null ? disk : source.version(); }
    }
    private record Projection(Version version, NoteMetadata metadata, String title, int bodyStart, List<String> warnings,
                              int metadataThroughLine, int titleThroughLine) {}
    private enum Kind { OPEN, REFRESH, PATHS, LIVE }
    private record Work(long epoch, Kind kind, Path root, VaultConfiguration.Loaded configuration,
                        List<Source> sources, Map<Path, Projection> cached, VaultScanner.Catalog disk,
                        Set<Path> paths, StorageOperation operation) {}
    private record Result(Work work, VaultConfiguration.Loaded configuration, VaultScanner.Catalog disk,
                          Map<Path, Projection> live, String error) {}
    private final Thread owner = Thread.currentThread();
    private final Runnable wakeup;
    private final ThreadPoolExecutor worker;
    private final Executor executor;
    private final Set<Path> refreshPaths = new LinkedHashSet<>();
    private FutureTask<Result> running;
    private Work active;
    private Kind pending;
    private long epoch, revision, due;
    private Path root;
    private Object identity = new Object();
    private VaultConfiguration.Loaded configuration;
    private VaultScanner.Catalog disk;
    private List<Source> sources = List.of();
    private Map<Path, Projection> live = Map.of();
    private List<Note> notes = List.of();
    private Map<Path, Note> byPath = Map.of();
    private String error;
    private boolean closed;

    NotesCatalogController(Runnable wakeup) {
        this.wakeup = Objects.requireNonNull(wakeup);
        worker = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(1), task -> {
            Thread thread = new Thread(task, "tuink-notes-catalog"); thread.setDaemon(true); return thread;
        });
        executor = worker;
    }
    NotesCatalogController(Runnable wakeup, Executor executor) {
        this.wakeup = Objects.requireNonNull(wakeup); this.executor = Objects.requireNonNull(executor); worker = null;
    }
    void open(Path projectRoot) {
        requireOwner();
        if (closed) return;
        epoch++; identity = new Object(); root = projectRoot == null ? null : projectRoot.toAbsolutePath().normalize();
        if (active != null) active.operation().requestCancellation();
        configuration = null; disk = null; live = Map.of(); notes = List.of(); byPath = Map.of(); sources = List.of(); error = null; refreshPaths.clear(); revision++;
        pending = root == null ? null : Kind.OPEN; due = 0;
        start(System.nanoTime());
    }
    void configuration(VaultConfiguration.Loaded loaded) {
        requireOwner();
        if (closed || root == null || !root.equals(loaded.configuration().root())) return;
        epoch++;
        if (active != null) active.operation().requestCancellation();
        configuration = loaded; identity = new Object(); disk = null; live = Map.of(); notes = List.of(); byPath = Map.of();
        sources = sources.stream().filter(source -> contains(source.path())).toList(); refreshPaths.clear(); error = null; revision++;
        pending = Kind.REFRESH; refreshPaths.clear(); due = 0; start(System.nanoTime());
    }
    /** A known publication or last-Source detach rereads only its affected paths. */
    void refresh(Path path) {
        requireOwner();
        if (closed || !contains(path)) return;
        if (pending != Kind.OPEN && pending != Kind.REFRESH) {
            if (refreshPaths.add(path.toAbsolutePath().normalize())) revision++;
            if (refreshPaths.size() > VaultScanner.Limits.defaults().maximumEntries()) { pending = Kind.REFRESH; refreshPaths.clear(); }
            else pending = Kind.PATHS;
            due = 0;
        }
    }
    void refresh() {
        requireOwner();
        if (configuration == null || closed) return;
        pending = Kind.REFRESH; refreshPaths.clear(); due = 0; revision++; start(System.nanoTime());
    }
    void sources(List<Source> captured, long now) {
        requireOwner();
        List<Source> next = captured.stream().filter(source -> contains(source.path())).toList();
        if (sameSources(sources, next)) return;
        var nextByDocument = new LinkedHashMap<DocumentId, Source>();
        var nextByPath = new LinkedHashMap<Path, Source>();
        for (Source source : next) { nextByDocument.put(source.snapshot().documentId(), source); nextByPath.put(source.path(), source); }
        for (Source previous : sources) {
            Source current = nextByDocument.get(previous.snapshot().documentId());
            if (current == null || !current.path().equals(previous.path())) refresh(previous.path());
            if (current != null && (!current.path().equals(previous.path())
                || !current.dirty() && (!current.version().equals(previous.version()) || previous.dirty()))) refresh(current.path());
        }
        sources = next;
        // Retire a Source immediately. Until its replacement is parsed, an older live projection
        // must not be mistaken for the current version; the row remains visibly pending.
        live = live.entrySet().stream().filter(entry -> {
            Source source = nextByPath.get(entry.getKey());
            return source != null && source.snapshot().documentId().equals(entry.getValue().version().documentId());
        })
            .collect(java.util.stream.Collectors.toUnmodifiableMap(Map.Entry::getKey, Map.Entry::getValue));
        var reused = new LinkedHashMap<>(live);
        for (Source source : next) {
            Projection cached = reused.get(source.path());
            if (presentationUnchanged(cached, source)) reused.put(source.path(), withVersion(cached, source.version()));
        }
        live = Map.copyOf(reused);
        rebuild();
        if (sources.stream().allMatch(this::projected)) { if (pending == Kind.LIVE) pending = null; }
        else if (pending == null || pending == Kind.LIVE) { pending = Kind.LIVE; due = now + DEBOUNCE; }
    }
    private static boolean sameSources(List<Source> a, List<Source> b) {
        if (a.size() != b.size()) return false;
        for (int index = 0; index < a.size(); index++) {
            Source x = a.get(index), y = b.get(index);
            if (!x.path().equals(y.path()) || !x.version().equals(y.version()) || x.dirty() != y.dirty()) return false;
        }
        return true;
    }
    /** Publish metadata already prepared by an accepted revision-guarded edit, without rereading its text. */
    void prepared(Source source, NoteDocument parsed, long now) {
        requireOwner(); if (closed || !contains(source.path())) return;
        var next = new ArrayList<>(sources.stream().filter(old -> !old.snapshot().documentId().equals(source.snapshot().documentId())
            && !old.path().equals(source.path())).toList());
        next.add(source); sources(next, now);
        var projected = new LinkedHashMap<>(live);
        projected.put(source.path(), projection(source.version(), parsed));
        live = Map.copyOf(projected);
        if (pending == Kind.LIVE && sources.stream().allMatch(this::projected)) pending = null;
        rebuild();
    }
    boolean contains(Path path) {
        if (configuration == null || path == null) return false;
        Path checked = path.toAbsolutePath().normalize(); var config = configuration.configuration();
        if (!checked.startsWith(config.notesRoot()) || checked.startsWith(config.attachmentsRoot()) || !VaultScanner.markdown(checked)) return false;
        for (Path component : config.notesRoot().relativize(checked)) if (component.toString().startsWith(".")) return false;
        return true;
    }
    long parsedRevision(Path path, DocumentId documentId) {
        requireOwner(); var value = live.get(path.toAbsolutePath().normalize());
        return value != null && value.version().documentId().equals(documentId) ? value.version().revision() : -1;
    }
    /** Unknown header changes revoke search coverage before their detached parse, including changes to excluded notes. */
    boolean membershipPending() {
        requireOwner();
        if (pending == Kind.OPEN || pending == Kind.REFRESH || active != null && (active.kind() == Kind.OPEN || active.kind() == Kind.REFRESH)) return true;
        for (Source source : sources) if (!metadataUnchanged(live.get(source.path()), source)) return true;
        var authoritative = new LinkedHashSet<Path>();
        for (Source source : sources) authoritative.add(source.path());
        for (Path path : refreshPaths) if (!authoritative.contains(path)) return true;
        if (active != null && active.kind() == Kind.PATHS)
            for (Path path : active.paths()) if (!authoritative.contains(path)) return true;
        return false;
    }
    private static boolean metadataUnchanged(Projection cached, Source source) {
        // A failed read settles its exact text revision but provides no prefix proof for later edits.
        return cached != null && cached.version().documentId().equals(source.snapshot().documentId())
            && (cached.version().revision() == source.snapshot().revision()
                || source.metadataBaseRevision() == cached.version().revision() && cached.metadataThroughLine() >= 0
                    && source.firstChangedLine() >= cached.metadataThroughLine());
    }
    private static boolean presentationUnchanged(Projection cached, Source source) {
        return metadataUnchanged(cached, source) && (cached.version().revision() == source.snapshot().revision()
            || source.firstChangedLine() >= cached.titleThroughLine());
    }
    private static Projection withVersion(Projection cached, Version version) {
        return new Projection(version, cached.metadata(), cached.title(), cached.bodyStart(), cached.warnings(),
            cached.metadataThroughLine(), cached.titleThroughLine());
    }
    private static Projection projection(Version version, NoteDocument parsed) {
        int metadata = parsed.frontmatterRange().isPresent() ? parsed.bodyStartLine()
            : parsed.editableMetadata() ? 1 : -1;
        int title = Integer.MAX_VALUE;
        if (parsed.titleProjection().origin() == dev.tuink.notes.TitleProjection.Origin.YAML) title = Math.max(0, metadata);
        else if (parsed.titleProjection().origin() == dev.tuink.notes.TitleProjection.Origin.H1 && parsed.titleProjection().rawSpan().isPresent()) {
            var span = parsed.titleProjection().rawSpan().orElseThrow(); String raw = parsed.raw();
            int line = 0, lineStart = 0;
            for (int index = 0; index < span.end(); index++) if (raw.charAt(index) == '\n') {
                line++; if (index < span.start()) lineStart = index + 1;
            }
            boolean atx = raw.substring(lineStart, span.start()).stripLeading().startsWith("#");
            title = Math.max(metadata, line + (atx ? 1 : 2));
        }
        return new Projection(version, parsed.metadata(), parsed.effectiveTitle(), parsed.bodyStart(), parsed.warnings(), metadata, title);
    }
    boolean collect(long now) {
        requireOwner(); boolean changed = false;
        if (running != null && running.isDone()) {
            Result result;
            try { result = running.get(); }
            catch (Exception failure) { result = new Result(active, null, null, Map.of(), "Cannot update notes: " + failure.getMessage()); }
            running = null; active = null;
            if (!closed && result.work().epoch() == epoch) {
                if (result.configuration() != null) {
                    if (configuration == null) identity = new Object();
                    configuration = result.configuration();
                    root = configuration.configuration().root();
                }
                if (result.disk() != null) disk = result.disk();
                if (result.error() != null) error = result.error();
                else if (result.work().kind() != Kind.LIVE) error = null;
                Map<Path, Projection> accepted = new LinkedHashMap<>(live);
                var versions = new LinkedHashMap<Path, Version>();
                for (Source source : sources) versions.put(source.path(), source.version());
                result.live().forEach((path, value) -> {
                    if (value.version().equals(versions.get(path))) accepted.put(path, value);
                });
                live = Map.copyOf(accepted); revision++; rebuild(); changed = true;
                if (configuration != null && sources.stream().anyMatch(source -> !projected(source)) && pending == null) {
                    pending = Kind.LIVE; due = now + DEBOUNCE;
                }
            }
        }
        start(now); return changed;
    }
    private void start(long now) {
        if (closed || running != null || pending == null || now < due) return;
        Work work = new Work(epoch, pending, root, configuration, List.copyOf(sources), live, disk, Set.copyOf(refreshPaths), StorageOperation.untracked());
        refreshPaths.clear();
        pending = null; active = work;
        running = new FutureTask<>(() -> execute(work)) {
            @Override protected void done() { wakeup.run(); }
        };
        try { executor.execute(running); }
        catch (RuntimeException | OutOfMemoryError unavailable) {
            work.operation().requestCancellation(); running.cancel(false); running = null; active = null;
            error = "Cannot start notes update: " + unavailable.getMessage(); revision++;
        }
    }
    private static Result execute(Work work) {
        VaultConfiguration.Loaded loaded = work.configuration(); VaultScanner.Catalog catalog = null;
        try {
            if (work.kind() == Kind.OPEN) {
                // The nearest configured ancestor owns a standalone document, just as Git discovery does.
                Path candidate = work.root();
                for (int depth = 0; candidate != null && depth < 256; depth++, candidate = candidate.getParent()) {
                    work.operation().checkCancelled();
                    try { Files.readAttributes(candidate.resolve(".tuink/vault.json"), BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS); }
                    catch (NoSuchFileException absent) { continue; }
                    loaded = VaultConfiguration.read(candidate, work.operation());
                    break;
                }
            }
            if (loaded == null) return new Result(work, null, null, Map.of(), null);
            if (work.kind() == Kind.PATHS && work.disk() != null) catalog = refreshEntries(work, loaded.configuration());
            else if (work.kind() != Kind.LIVE) catalog = VaultScanner.scan(loaded.configuration(), work.operation());
            var projected = new LinkedHashMap<Path, Projection>();
            for (Source source : work.sources()) {
                work.operation().checkCancelled();
                Projection cached = work.cached().get(source.path());
                if (presentationUnchanged(cached, source) && (work.kind() != Kind.REFRESH || cached.metadataThroughLine() != -2)) {
                    projected.put(source.path(), withVersion(cached, source.version())); continue;
                }
                try {
                    NoteDocument parsed = read(source.snapshot(), source.path(), work.operation());
                    projected.put(source.path(), projection(source.version(), parsed));
                } catch (IOException failure) {
                    work.operation().checkCancelled();
                    projected.put(source.path(), new Projection(source.version(), NoteMetadata.empty(), source.path().getFileName().toString(),
                        0, List.of("Cannot inspect live note: " + failure.getMessage()), -2, Integer.MAX_VALUE));
                }
            }
            return new Result(work, loaded, catalog, Map.copyOf(projected), null);
        } catch (IOException | RuntimeException failure) {
            return new Result(work, loaded, catalog, Map.of(), failure.getMessage() == null ? "Cannot read notes" : failure.getMessage());
        }
    }
    private static VaultScanner.Catalog refreshEntries(Work work, VaultConfiguration config) throws IOException {
        var entries = new LinkedHashMap<Path, VaultScanner.Entry>();
        for (var entry : work.disk().entries()) entries.put(entry.path(), entry);
        var issues = new ArrayList<>(work.disk().issues().stream().filter(issue -> !work.paths().contains(issue.path())).toList());
        boolean incomplete = work.disk().incomplete(); var limits = VaultScanner.Limits.defaults();
        long bytes = entries.values().stream().mapToLong(entry -> entry.version().byteSize()).sum();
        long metadata = entries.values().stream().mapToLong(NotesCatalogController::weight).sum();
        for (Path path : work.paths()) {
            work.operation().checkCancelled(); var old = entries.get(path);
            try {
                var entry = VaultScanner.read(config, path, limits, work.operation()).entry();
                long nextBytes = bytes - (old == null ? 0 : old.version().byteSize()) + entry.version().byteSize();
                long nextMetadata = metadata - (old == null ? 0 : weight(old)) + weight(entry);
                if (old == null && entries.size() >= limits.maximumEntries() || nextBytes > limits.maximumTotalBytes()
                    || nextMetadata > limits.maximumMetadataCharacters()) throw new IOException("Notes catalog limit reached; refresh the folder");
                entries.put(path, entry); bytes = nextBytes; metadata = nextMetadata;
            } catch (NoSuchFileException missing) {
                if (old != null) { entries.remove(path); bytes -= old.version().byteSize(); metadata -= weight(old); }
            } catch (IOException failure) {
                work.operation().checkCancelled(); incomplete = true;
                if (issues.size() < 256) issues.add(new VaultScanner.Issue(path, failure.getMessage() == null ? "Cannot refresh note" : failure.getMessage()));
            }
        }
        return new VaultScanner.Catalog(List.copyOf(entries.values()), issues, incomplete, work.disk().visited(), bytes);
    }
    private static long weight(VaultScanner.Entry entry) {
        NoteMetadata metadata = entry.metadata(); long weight = 256L + entry.path().toString().length() + entry.effectiveTitle().length();
        if (metadata.title() != null) weight += metadata.title().length();
        for (String value : metadata.tags()) weight += 32L + value.length();
        for (String value : metadata.attachments()) weight += 32L + value.length();
        for (String value : entry.warnings()) weight += 32L + value.length();
        return weight;
    }
    static NoteDocument read(DocumentSnapshot snapshot, Path path, TextReadOperation operation) throws IOException {
        StringBuilder raw = new StringBuilder(); var source = snapshot.source();
        long known = source.utf16Length();
        if (known >= 0 && known > MAX_TEXT - (source.lineCount() - 1L)) throw new IOException("Note exceeds the metadata read limit");
        for (int line = 0; line < source.lineCount(); line++) {
            operation.checkCancelled();
            if (line != 0) {
                if (raw.length() == MAX_TEXT) throw new IOException("Note exceeds the metadata read limit");
                raw.append('\n');
            }
            try (var chunks = source.openLineChunks(line, 16 * 1024, operation)) {
                while (chunks.next()) {
                    operation.checkCancelled();
                    CharSequence text = chunks.text();
                    if (text.length() > MAX_TEXT - raw.length()) throw new IOException("Note exceeds the metadata read limit");
                    raw.append(text);
                }
            }
        }
        operation.checkCancelled();
        return NoteDocument.parse(raw.toString(), path.getFileName().toString());
    }
    private void rebuild() {
        var entries = new LinkedHashMap<Path, Note>();
        if (disk != null) for (var entry : disk.entries()) entries.put(entry.path(), new Note(entry.path(), entry.metadata(), entry.effectiveTitle(),
            entry.bodyStart(), entry.warnings(), entry.modifiedTime().toInstant(), null, entry));
        for (Source source : sources) {
            Projection value = live.get(source.path()); Note previous = entries.get(source.path());
            var warnings = value == null || !value.version().equals(source.version()) ? List.of(UiSymbols.label("Updating live note metadata…")) : value.warnings();
            entries.put(source.path(), new Note(source.path(), value == null ? NoteMetadata.empty() : value.metadata(),
                value == null ? source.path().getFileName().toString() : value.title(), value == null ? 0 : value.bodyStart(), warnings,
                previous == null ? null : previous.fileModified(), source, previous == null ? null : previous.disk()));
        }
        List<Note> next = List.copyOf(entries.values());
        if (!next.equals(notes)) { notes = next; byPath = Map.copyOf(entries); revision++; }
    }
    List<NotesSearch.Source> searchSources(NotesPanel.Scope scope) {
        return searchSources(Set.of(scope));
    }
    List<NotesSearch.Source> searchSources(Set<NotesPanel.Scope> scopes) {
        requireOwner();
        var selected = Set.copyOf(scopes);
        if (selected.isEmpty()) return List.of();
        var groups = NoteGroups.build(notes.stream().map(note -> new NoteGroups.Note(note.path().toString(), note.title(), note.metadata(), note.fileModified())).toList(), NoteGroups.Sort.TITLE, false);
        var ids = new LinkedHashSet<String>();
        for (var scope : selected)
            ids.addAll(groups.ids(new NoteGroups.Scope(NoteGroups.Group.valueOf(scope.group().name()), scope.tag())));
        var config = configuration == null ? null : configuration.configuration();
        var result = new ArrayList<NotesSearch.Source>();
        for (Note note : notes) if (ids.contains(note.path().toString())) {
            Projection captured = live.get(note.path());
            String failed = note.source() != null && captured != null && captured.version().equals(note.version())
                && captured.metadataThroughLine() == -2 ? String.join("; ", captured.warnings()) : null;
            result.add(new NotesSearch.Source() {
                public String id() { return note.path().toString(); }
                public NotesSearch.Input read(NotesSearch.Control control) throws IOException {
                    control.checkpoint();
                    if (failed != null) throw new IOException(failed);
                    if (note.source() != null) return new NotesSearch.Input(NotesCatalogController.read(note.source().snapshot(), note.path(), new TextReadOperation() {
                        @Override public void checkCancelled() { control.checkpoint(); }
                        @Override public boolean cancelled() { control.checkpoint(); return false; }
                        @Override public void progress(long completed, long total) { control.checkpoint(); }
                    }), note.version());
                    if (config == null || note.disk() == null) throw new IOException("The note is no longer in this vault");
                    var operation = new StorageOperation(StorageOperation.Phase.INSPECTING);
                    control.checkpoint();
                    var read = VaultScanner.loadEntry(config, note.disk(), VaultScanner.Limits.defaults(), operation, control::checkpoint);
                    control.checkpoint();
                    return new NotesSearch.Input(NoteDocument.parse(read.raw(), note.path().getFileName().toString()), note.version());
                }
            });
        }
        return List.copyOf(result);
    }
    Note note(Path path) { requireOwner(); return path == null ? null : byPath.get(path.toAbsolutePath().normalize()); }
    List<Note> notes() { return notes; }
    long revision() { return revision; }
    Object identity() { return identity; }
    VaultConfiguration.Loaded configuration() { return configuration; }
    boolean busy() { return running != null || pending != null; }
    boolean ready() { return running != null && running.isDone(); }
    private boolean projected(Source source) { var value = live.get(source.path()); return value != null && value.version().equals(source.version()); }
    boolean complete() { return !busy() && disk != null && !disk.incomplete() && error == null && !membershipPending()
        && sources.stream().allMatch(this::projected) && notes.stream().allMatch(note -> note.warnings().isEmpty()); }
    String warning() {
        if (error != null) return error;
        if (disk != null && !disk.issues().isEmpty()) return disk.issues().getFirst().reason();
        return busy() ? UiSymbols.label("Updating notes…") : null;
    }
    long nanosUntilWakeup(long now) { return ready() ? 0 : running != null ? TimeUnit.MILLISECONDS.toNanos(100) : pending != null ? Math.max(0, due - now) : -1; }
    private void requireOwner() { if (Thread.currentThread() != owner) throw new IllegalStateException("Notes catalog belongs to its window"); }
    @Override public void close() {
        requireOwner(); closed = true; epoch++; pending = null;
        if (active != null) active.operation().requestCancellation();
        if (worker != null) worker.shutdown(); sources = List.of(); notes = List.of(); byPath = Map.of(); live = Map.of(); disk = null; configuration = null; refreshPaths.clear();
    }
}
