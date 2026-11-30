package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
import dev.tuiframe.explorer.file.ExplorerOperations;
import dev.tuink.editor.command.DocumentCommandTarget;
import dev.tuink.editor.command.DocumentCommand;
import dev.tuink.editor.command.DocumentCommandResult;
import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.document.TextEdit;
import dev.tuink.editor.document.TextPosition;
import dev.tuink.editor.document.TextRange;
import dev.tuink.editor.document.WorkspaceEdit;
import dev.tuink.editor.session.document.WorkspaceEditResult;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.editor.storage.ResourceBinding;
import dev.tuink.notes.NoteDocument;
import dev.tuink.notes.NoteMetadata;
import dev.tuink.notes.NotePatch;
import dev.tuink.notes.NotesSearch;
import dev.tuink.notes.jvm.VaultConfiguration;
import dev.tuink.notes.jvm.VaultFiles;
import dev.tuink.notes.jvm.VaultScanner;
import dev.tuink.storage.jvm.FileBaseline;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

/** Notes application workflow. Text changes enter the existing session; disk writes use its host's receipts. */
final class NotesWorkbench implements AutoCloseable {
    interface Host {
        List<TuiDocumentSession> sources();
        TuiDocumentSession activeSource();
        default Path activePath() {
            var source = activeSource(); return source == null ? null : sourcePath(source);
        }
        boolean owns(TuiDocumentSession source);
        void open(OpenRequest request);
        default void openSearch(SearchResultOpenRequest request, OpenRequest sourceFallback) { open(sourceFallback); }
        default void revokeSearchNavigation() {}
        void modal(boolean visible);
        void focus(TuiDocumentSession source);
        void notice(String text, boolean error);
        List<ExplorerFileController.Binding> bindings();
        void fileReceipt(ExplorerFileController.Outcome outcome);
        void invalidate();
    }
    record OpenRequest(Object vault, long authorization, Path path, Object version, Consumer<TuiDocumentSession> accept,
                       boolean applyOpeningPreferences) {
        OpenRequest(Object vault, long authorization, Path path, Object version, Consumer<TuiDocumentSession> accept) {
            this(vault, authorization, path, version, accept, false);
        }
    }
    private record ParsedEdit(NoteDocument parsed, WorkspaceEdit edit) {}
    private record ImportedAttachment(VaultFiles.AttachmentReceipt receipt, ExplorerFileController.Outcome outcome) {}
    private final UiSessionState ui;
    private final DocumentIoController io;
    private final PagedTextController text;
    private final Host host;
    final NotesCatalogController catalog;
    final NotesSearchController search;
    private final Map<DocumentId, NotesCatalogController.Source> captured = new LinkedHashMap<>();
    private Map<String, Object> searchVersions = Map.of();
    private Set<NotesPanel.Scope> searchScopes;
    private long shownRevision = -1, membershipRevision, authorization, modeGeneration;
    private long inventoryRevision = -1;
    private Object inventoryVault;
    private Object shownIdentity;
    private TuiDocumentSession dialogSource;
    private DocumentCommandTarget dialogTarget;
    private ResourceBinding dialogBinding;
    private Object dialogVault;
    private VaultScanner.Entry deleteTarget;
    private StorageOperation mutation;
    private boolean closed, focusOverviewAfterConfiguration;

    NotesWorkbench(UiSessionState ui, DocumentIoController io, PagedTextController text, Host host) {
        this(ui, io, text, host, new NotesCatalogController(host::invalidate), new NotesSearchController(host::invalidate));
    }
    NotesWorkbench(UiSessionState ui, DocumentIoController io, PagedTextController text, Host host,
                   NotesCatalogController catalog, NotesSearchController search) {
        this.ui = ui; this.io = io; this.text = text; this.host = host;
        this.catalog = Objects.requireNonNull(catalog); this.search = Objects.requireNonNull(search);
        search.active(ui.sidebar.notesMode(), System.nanoTime());
    }
    void openProject(Path root) {
        host.revokeSearchNavigation();
        authorization++; cancel(); captured.clear(); searchVersions = Map.of(); searchScopes = null;
        ui.sidebar.notesSearch.scope(ui.sidebar.notes.scope());
        inventoryRevision = -1; inventoryVault = null;
        mode(false); ui.notesAvailable = false; ui.notesAutomatic = false; catalog.open(root);
        search.inventory(catalog.identity(), ++membershipRevision, List.of(), System.nanoTime());
        search.stop();
        shownRevision = -1; shownIdentity = null;
    }
    boolean tick(long now) {
        if (closed) return false;
        search.preferences(ui.searchPreferences.automatic(), ui.searchPreferences.maximumMatches());
        search.active(ui.sidebar.notesMode(), now);
        boolean changed = catalog.collect(now);
        var next = new LinkedHashMap<DocumentId, NotesCatalogController.Source>();
        for (var session : host.sources()) {
            var document = session.document(); var id = document.documentId();
            Path path = sourcePath(session);
            if (!catalog.contains(path) || next.containsKey(id)) continue;
            long revision = session.view().model().revision(); boolean dirty = session.view().state().isDirty();
            long stateRevision = document.status().recoveryRevision();
            long metadataBase = catalog.parsedRevision(path, id);
            int firstChanged = metadataBase < 0 ? 0 : session.view().model().firstChangedLineSince(metadataBase);
            var previous = captured.get(id);
            var source = previous != null && previous.path().equals(path.toAbsolutePath().normalize())
                && previous.snapshot().revision() == revision && previous.dirty() == dirty && previous.stateRevision() == stateRevision ? previous
                : new NotesCatalogController.Source(path, document.snapshot(), dirty, stateRevision, metadataBase, firstChanged);
            next.put(id, source);
        }
        captured.clear(); captured.putAll(next);
        catalog.sources(List.copyOf(captured.values()), now);
        ui.notesAvailable = catalog.configuration() != null;
        ui.notesAutomatic = ui.notesAvailable && catalog.configuration().configuration().automatic();
        if (shownIdentity != catalog.identity()) {
            shownIdentity = catalog.identity(); shownRevision = -1;
            mode(ui.notesAvailable);
            if (ui.notesAvailable) ui.sidebar.notesAutomatic(catalog.configuration().configuration().automatic());
        }
        if (catalog.revision() != shownRevision) {
            shownRevision = catalog.revision(); changed = true;
            ui.sidebar.notes.update(catalog.notes().stream().map(note -> new NotesPanel.Note(note.path(), note.title(), note.metadata().tags(),
                note.metadata().favorited(), note.metadata().deleted(), note.source() != null && note.source().dirty(),
                note.metadata().created(), note.metadata().modified(), note.fileModified(),
                String.join("; ", note.warnings()))).toList(), catalog.complete(), catalog.warning());
            ui.sidebar.notesSearch.scopes(catalog.notes().stream().flatMap(note -> note.metadata().tags().stream()).distinct().sorted().toList());
            ui.sidebar.notesSearch.titles(catalog.notes().stream().collect(java.util.stream.Collectors.toUnmodifiableMap(
                note -> note.path().toString(), NotesCatalogController.Note::title)));
        }
        boolean uncertain = ui.sidebar.notesMode() && catalog.membershipPending();
        if (uncertain) search.freezeCoverage();
        updateInventory(now);
        if (uncertain) search.freezeCoverage(); else if (ui.sidebar.notesMode()) search.resumeCoverage(now);
        if (search.collect(now)) changed = true;
        var observed = search.state();
        if (!catalog.complete() && observed.finished() != null && observed.finished().outcome() == NotesSearch.Outcome.COMPLETE) {
            var finished = observed.finished();
            observed = new NotesSearchController.State(observed.query(), observed.caseSensitive(), observed.generation(), observed.resultGeneration(),
                observed.membershipRevision(), observed.pending(), observed.running(), observed.stale(), observed.hits(), observed.issues(), observed.progress(),
                new NotesSearch.Finished(NotesSearch.Outcome.PARTIAL, finished.notes(), finished.matchingNotes(), finished.matches(), finished.skipped(),
                    "Notes inventory is incomplete"), observed.error(), observed.options());
        }
        ui.sidebar.notesSearch.update(observed);
        return changed;
    }
    private void updateInventory(long now) {
        Set<NotesPanel.Scope> scopes = Set.copyOf(ui.sidebar.notesSearch.selectedScopes());
        if (!ui.sidebar.notesMode() || shownRevision < 0 || inventoryRevision == catalog.revision()
            && inventoryVault == catalog.identity() && Objects.equals(searchScopes, scopes)) return;
        var inputs = catalog.searchSources(scopes);
        var versions = new LinkedHashMap<String, Object>();
        for (var input : inputs) {
            var note = catalog.note(Path.of(input.id()));
            versions.put(input.id(), note.version());
        }
        boolean membership = !Objects.equals(searchScopes, scopes) || !searchVersions.keySet().equals(versions.keySet());
        boolean contents = !versions.equals(searchVersions);
        if (membership) host.revokeSearchNavigation();
        search.inventory(catalog.identity(), membership ? ++membershipRevision : membershipRevision, inputs, now);
        if (!membership && contents) search.changed(ui.sidebar.notesSearch.query().text(), ui.sidebar.notesSearch.options(), now);
        searchVersions = Map.copyOf(versions); searchScopes = scopes;
        inventoryRevision = catalog.revision(); inventoryVault = catalog.identity();
    }
    void mode(boolean active) {
        if (active && !ui.notesAvailable) { host.notice(catalog.busy() ? "Wait for the notes folder to finish opening" : "Choose a notes folder first", false); return; }
        if (ui.sidebar.notesMode() == active) return;
        host.revokeSearchNavigation();
        authorization++; cancel(); modeGeneration++; ui.sidebar.notesMode(active);
        search.active(active, System.nanoTime());
        if (active) { inventoryRevision = -1; searchScopes = null; updateInventory(System.nanoTime()); }
        host.invalidate();
    }
    long modeGeneration() { return modeGeneration; }
    private static Path sourcePath(TuiDocumentSession source) {
        var binding = source.document().binding(); Path physical = JvmDocumentStorage.boundPhysicalPath(binding);
        return physical == null ? JvmDocumentStorage.pathOf(binding.resource()) : physical;
    }
    void settings(boolean useCurrentFolder) {
        if (ui.project.root() == null && catalog.configuration() == null) { host.notice("Open a folder first", false); return; }
        if (catalog.busy() && catalog.configuration() == null) { host.notice("Wait for folder inspection to finish", false); return; }
        if (io.busy()) { host.notice("A file operation is already in progress", false); return; }
        var loaded = catalog.configuration();
        var config = loaded == null ? VaultConfiguration.defaults(ui.project.root()) : loaded.configuration();
        show(NotesDialogs.State.settings(config.notesDirectory(), config.attachmentsDirectory(), config.automatic()), null);
        focusOverviewAfterConfiguration = useCurrentFolder;
    }
    void toggleAutomatic() {
        if (closed || catalog.configuration() == null) return;
        if (io.busy()) { host.notice("A file operation is already in progress", false); return; }
        var loaded = catalog.configuration(); var previous = loaded.configuration();
        Path root = previous.root(); Object vault = catalog.identity();
        var config = new VaultConfiguration(root, previous.notesDirectory(), previous.attachmentsDirectory(), !previous.automatic());
        var operation = new StorageOperation(StorageOperation.Phase.STAGING);
        mutation = operation; host.invalidate();
        io.submitMutation(() -> VaultConfiguration.replace(loaded, config, operation), completion -> {
            if (mutation == operation) mutation = null;
            boolean current = !closed && catalog.identity() == vault && catalog.configuration() == loaded;
            if (!completion.succeeded()) {
                if (current) host.notice(completion.failure().getMessage(), true);
            } else if (current) {
                acceptConfiguration(completion.value());
                host.notice(config.automatic() ? "Automatic Notes overview: on"
                    : "Automatic Notes overview: off", false);
            } else if (!closed) host.notice("Saved notes configuration: " + config.configurationPath(), false);
            host.invalidate();
        });
    }
    void create() {
        if (!available() || ui.sidebar.notes.scope().group() == NotesPanel.Group.TRASH) return;
        var scope = ui.sidebar.notes.scope();
        show(NotesDialogs.State.newNote(scope.group() == NotesPanel.Group.TAGS ? scope.tag() : "", scope.group() == NotesPanel.Group.FAVORITE), null);
    }
    private boolean available() {
        if (ui.notesAvailable && ui.sidebar.notesMode()) return true;
        host.notice("Enable Notes for this folder first", false); return false;
    }
    private NotesCatalogController.Note selected() {
        Path path = ui.sidebar.focused && ui.sidebar.notesFocused() && ui.sidebar.notes.selectedNote() != null ? ui.sidebar.notes.selectedNote().path() : null;
        if (path == null) path = host.activePath();
        var note = path == null ? null : catalog.note(path);
        if (note == null) host.notice("Select a note from this folder", false);
        return note;
    }
    void properties(boolean attachments) { if (available()) { var note = selected(); if (note != null) properties(note, attachments); } }
    private void properties(NotesCatalogController.Note note, boolean attachments) {
        open(note, source -> {
            DocumentSnapshot snapshot = source.document().snapshot(); ResourceBinding binding = source.document().binding();
            Object vault = catalog.identity(); long intent = authorization;
            perform(source, snapshot, binding, vault, intent, operation -> NotesCatalogController.read(snapshot, note.path(), operation), parsed -> {
                if (!current(source, snapshot, binding, vault, intent)) return;
                var metadata = parsed.metadata();
                var form = NotesDialogs.State.properties(metadata.title(), NotesDialogs.tagText(metadata.tags()), metadata.favorited(), metadata.deleted(),
                    metadata.attachments(), metadata.created(), metadata.modified());
                form.editable = parsed.editableMetadata(); form.warning = String.join("; ", parsed.warnings());
                show(form, source);
                if (attachments) attachments(form.draft());
            });
        });
    }
    void metadata(UnaryOperator<NoteMetadata> change) {
        if (!available()) return;
        var note = selected(); if (note == null) return;
        metadata(note, change);
    }
    private void metadata(NotesCatalogController.Note note, UnaryOperator<NoteMetadata> change) {
        open(note, source -> edit(source, change, () -> host.notice("Note properties updated; save to write the file", false)));
    }
    void delete() {
        if (!available()) return;
        var note = selected(); if (note == null || !note.metadata().deleted()) return;
        delete(note);
    }
    private void delete(NotesCatalogController.Note note) {
        if (!note.metadata().deleted()) return;
        if (note.source() != null && note.source().dirty()) { host.notice("Save or discard this note's changes before permanent deletion", false); return; }
        if (note.disk() == null || !note.disk().metadata().deleted()) { host.notice("Save the Trash property before permanent deletion", false); return; }
        deleteTarget = note.disk(); show(NotesDialogs.State.delete(note.title(), note.path().toString()), null);
    }
    private void show(NotesDialogs.State state, TuiDocumentSession source) {
        authorization++; ui.sidebar.closeMenus(); ui.notesDialog = state; dialogSource = source; dialogVault = catalog.identity();
        dialogTarget = source == null ? null : source.document().commandTarget(source.viewId());
        dialogBinding = source == null ? null : source.document().binding();
        if (state.mode == NotesDialogs.Mode.PROPERTIES || state.mode == NotesDialogs.Mode.ATTACHMENTS) state.editable &= !ui.readingModeSetting;
        state.knownTags(catalog.notes().stream().flatMap(note -> note.metadata().tags().stream()).distinct().sorted().toList());
        host.modal(true); host.invalidate();
    }
    boolean current(OpenRequest request) { return !closed && request.vault() == catalog.identity() && request.authorization() == authorization; }
    boolean version(OpenRequest request, TuiDocumentSession source) {
        if (!current(request) || !host.owns(source) || !request.path().equals(sourcePath(source))) return false;
        if (request.version() instanceof NotesCatalogController.Version live)
            return live.documentId().equals(source.document().documentId()) && live.revision() == source.view().model().revision()
                && live.stateRevision() == source.document().status().recoveryRevision();
        Object expected = request.version() instanceof VaultScanner.Entry entry ? entry.version() : request.version();
        return !source.view().state().isDirty() && expected instanceof FileBaseline baseline
            && source.document().binding().version() instanceof FileBaseline actual
            && baseline.byteSize() == actual.byteSize() && baseline.sha256().equals(actual.sha256());
    }
    boolean opened(OpenRequest request, TuiDocumentSession source) {
        if (!version(request, source)) { if (current(request)) host.notice("The note changed since selection; refresh the notes folder", false); return false; }
        request.accept().accept(source);
        return true;
    }
    private void open(NotesCatalogController.Note note, Consumer<TuiDocumentSession> accept) {
        open(note, accept, false);
    }
    private void open(NotesCatalogController.Note note, Consumer<TuiDocumentSession> accept, boolean applyOpeningPreferences) {
        if (io.busy()) { host.notice("A file operation is already in progress", false); return; }
        host.open(new OpenRequest(catalog.identity(), ++authorization, note.path(), note.version(), accept, applyOpeningPreferences));
    }
    void action(NotesPanel.Action action) {
        if (closed) return;
        switch (action.kind()) {
            case SCOPE_CHANGED -> {
                authorization++; ui.sidebar.notesSearch.scope(action.scope()); updateInventory(System.nanoTime()); host.invalidate();
            }
            case CREATE -> create();
            case SETTINGS -> settings(false);
            case REFRESH -> refresh();
            case OPEN, PROPERTIES, ATTACHMENTS -> {
                if (!available()) return;
                var note = action.path() == null ? null : catalog.note(action.path()); if (note == null) return;
                if (action.kind() == NotesPanel.Kind.OPEN) open(note, host::focus, true);
                else properties(note, action.kind() == NotesPanel.Kind.ATTACHMENTS);
            }
            case FAVORITE, TRASH, RESTORE, DELETE -> {
                if (!available()) return;
                var note = action.path() == null ? null : catalog.note(action.path()); if (note == null) return;
                if (action.kind() == NotesPanel.Kind.DELETE) delete(note);
                else metadata(note, value -> new NoteMetadata(value.title(), value.tags(), value.created(), value.modified(),
                    action.kind() == NotesPanel.Kind.FAVORITE ? !value.favorited() : value.favorited(),
                    action.kind() == NotesPanel.Kind.TRASH || action.kind() != NotesPanel.Kind.RESTORE && value.deleted(), value.attachments()));
            }
            default -> { }
        }
    }
    void searchAction(NotesSearchPanel.Action action) {
        long now = System.nanoTime();
        switch (action.kind()) {
            case CHANGED -> searchChanged();
            case REQUEST -> { host.revokeSearchNavigation(); authorization++; updateInventory(now); search.request(now); }
            case STOP -> { host.revokeSearchNavigation(); authorization++; search.stop(); }
            case SCOPE -> { host.revokeSearchNavigation(); authorization++; ui.sidebar.notesSearch.selectScopes(action.scopes()); updateInventory(now); }
            case OPEN_HIT -> navigate(action.hit(), action.generation());
            default -> { }
        }
        host.invalidate();
    }
    void searchChanged() {
        host.revokeSearchNavigation();
        authorization++;
        search.changed(ui.sidebar.notesSearch.query().text(), ui.sidebar.notesSearch.options(), System.nanoTime());
    }
    private void navigate(NotesSearch.Hit hit, long generation) {
        if (hit == null || generation != search.generation() || search.state().resultGeneration() != generation || search.state().stale()
            || !Objects.equals(searchScopes, ui.sidebar.notesSearch.selectedScopes())) {
            host.notice("Search results changed; select a current result", false); return;
        }
        var note = catalog.note(Path.of(hit.id()));
        if (note == null || !Objects.equals(hit.version(), note.version())) { search.changed(search.state().query(), search.state().options(), System.nanoTime()); return; }
        String query = search.state().query(); var options = search.state().options();
        Set<NotesPanel.Scope> scopes = Set.copyOf(ui.sidebar.notesSearch.selectedScopes());
        Object vault = catalog.identity(); long intent = ++authorization; long membership = membershipRevision;
        java.util.function.BooleanSupplier authority = () -> !closed && ui.sidebar.notesMode() && catalog.identity() == vault
            && authorization == intent && membershipRevision == membership
            && query.equals(search.state().query()) && options.equals(search.state().options())
            && scopes.equals(ui.sidebar.notesSearch.selectedScopes());
        var version = note.version() instanceof NotesCatalogController.Version live
            ? new ResourceRangeOpenRequest.Version(live.documentId(), live.revision(), live.stateRevision(), null)
            : ResourceRangeOpenRequest.Version.disk(note.disk().version());
        var mode = note.disk() == null ? dev.tuink.editor.storage.DocumentOpenMode.DETECT : note.disk().openMode();
        var request = new SearchResultOpenRequest(note.path(), mode, version, query, options, true,
            hit.kind() == NotesSearch.Kind.TITLE ? "Title result: showing the note body; open Properties to edit the title" : "",
            (snapshot, operation) -> matchRange(NotesCatalogController.read(snapshot, note.path(), operation), hit, query, options,
                dev.tuink.core.SearchOperationContext.cancellable(SearchPresentation.INTERACTIVE_SEARCH_WORK_LIMIT, operation::cancelled)),
            authority, () -> { catalog.refresh(note.path()); search.changed(query, options, System.nanoTime());
                host.notice("The note changed since search; select a current result", false); });
        var fallback = new OpenRequest(vault, intent, note.path(), note.version(), source -> {
            DocumentSnapshot snapshot = source.document().snapshot(); Path path = note.path();
            ResourceBinding binding = source.document().binding();
            DocumentCommandTarget target = source.document().commandTarget(source.viewId());
            perform(source, snapshot, binding, vault, intent, operation -> {
                NoteDocument parsed = NotesCatalogController.read(snapshot, path, operation);
                return matchRange(parsed, hit, query, options,
                    dev.tuink.core.SearchOperationContext.cancellable(SearchPresentation.INTERACTIVE_SEARCH_WORK_LIMIT, operation::cancelled));
            }, range -> {
                // Admitting this exact disk note as a live Source changes the inventory generation.
                // The captured user intent and admitted immutable version remain authoritative.
                if (!authority.getAsBoolean() || !current(source, snapshot, binding, vault, intent)) return;
                var outcome = source.document().execute(target, new DocumentCommand.Select(DocumentCommand.SelectionAction.RESTORE, range.end(), range.start()));
                if (outcome instanceof DocumentCommandResult.Applied) host.focus(source);
            });
        });
        host.openSearch(request, fallback);
    }
    static TextRange matchRange(NoteDocument parsed, NotesSearch.Hit hit, String query, boolean sensitive) throws IOException {
        return matchRange(parsed, hit, query, new dev.tuink.editor.search.SearchOptions(!sensitive,
            dev.tuink.editor.search.SearchOptions.MatchMode.SUBSTRING, false));
    }
    static TextRange matchRange(NoteDocument parsed, NotesSearch.Hit hit, String query,
                                dev.tuink.editor.search.SearchOptions options) throws IOException {
        return matchRange(parsed, hit, query, options,
            dev.tuink.core.SearchOperationContext.bounded(SearchPresentation.INTERACTIVE_SEARCH_WORK_LIMIT));
    }
    static TextRange matchRange(NoteDocument parsed, NotesSearch.Hit hit, String query,
                                dev.tuink.editor.search.SearchOptions options, dev.tuink.core.SearchOperationContext context) throws IOException {
        String projection = hit.kind() == NotesSearch.Kind.TITLE ? parsed.effectiveTitle() : parsed.raw();
        int first = hit.lineStart();
        if (first < 0) {
            first = Math.min(hit.start(), projection.length());
            while (first > 0 && projection.charAt(first - 1) != '\n' && projection.charAt(first - 1) != '\r') first--;
        }
        int last = first;
        while (last < projection.length() && projection.charAt(last) != '\n' && projection.charAt(last) != '\r') last++;
        var matcher = dev.tuink.core.SearchMatcher.compile(query, options, context);
        if (hit.kind() == NotesSearch.Kind.BODY && hit.start() < parsed.bodyStart()
            || first > projection.length() || first > hit.start() || hit.end() > last
            || first > 0 && projection.charAt(first - 1) != '\n' && projection.charAt(first - 1) != '\r'
            || !matcher.matchesRange(projection.subSequence(first, last), hit.start() - first, hit.end() - first, context))
            throw new IOException("The note no longer contains this match");
        int start = hit.kind() == NotesSearch.Kind.TITLE ? parsed.bodyStart() : hit.start();
        int end = hit.kind() == NotesSearch.Kind.TITLE ? start : hit.end();
        return new TextRange(position(parsed.raw(), start), position(parsed.raw(), end));
    }
    void refresh() { catalog.refresh(); host.invalidate(); }
    void saved(Path path) { if (!closed) { catalog.refresh(path); host.invalidate(); } }
    void dialog(NotesDialogs.Action action) {
        var state = ui.notesDialog; if (state == null || action.kind() == NotesDialogs.Kind.NONE) return;
        if (action.kind() == NotesDialogs.Kind.CANCEL) { cancel(); return; }
        if (state.busy || dialogVault != catalog.identity()) return;
        switch (action.kind()) {
            case APPLY -> {
                if (state.mode == NotesDialogs.Mode.NEW) create(state, action.draft());
                else if (state.mode == NotesDialogs.Mode.SETTINGS) configure(state, action.draft());
                else if (state.mode == NotesDialogs.Mode.DELETE) delete(state);
                else applyProperties(state, action.draft());
            }
            case ATTACHMENTS -> { applyProperties(state, action.draft(), () -> attachments(action.draft())); }
            case ADD_ATTACHMENT -> importAttachment(state, action.attachment());
            case REMOVE_ATTACHMENT -> attachmentChange(state, action.attachment(), false);
            case INSERT_LINK -> insertLink(state, action.attachment());
            case OPEN_ATTACHMENT -> openAttachment(state, action.attachment());
            default -> { }
        }
    }
    private void create(NotesDialogs.State state, NotesDialogs.Draft draft) {
        if (io.busy()) return;
        var config = catalog.configuration().configuration(); Object vault = catalog.identity(); long intent = authorization;
        Instant created = Instant.now(); var operation = beginMutation(state);
        io.submitMutation(() -> VaultFiles.createNote(config, draft.title(), draft.tags(), draft.favorite(), created, operation), completion -> {
            finishMutation(state);
            if (!completion.succeeded()) { failure(state, completion.failure()); return; }
            var receipt = completion.value();
            if (receipt.receipt() == null) { failure(state, new IOException("The note creation has no publication receipt")); return; }
            if (!closed && catalog.identity() == vault) catalog.refresh(receipt.path());
            if (!closed && ui.notesDialog == state && catalog.identity() == vault && intent == authorization) {
                dismiss();
                host.open(new OpenRequest(vault, ++authorization, receipt.path(), receipt.receipt().baseline(), host::focus));
            } else if (!closed) host.notice("Created note: " + receipt.path(), false);
            host.invalidate();
        });
    }
    private void configure(NotesDialogs.State state, NotesDialogs.Draft draft) {
        if (io.busy()) return;
        var loaded = catalog.configuration();
        Path root = loaded == null ? ui.project.root() : loaded.configuration().root(); Object vault = catalog.identity();
        VaultConfiguration config;
        try { config = new VaultConfiguration(root, draft.notesDirectory(), draft.attachmentsDirectory(), draft.automatic()); }
        catch (IllegalArgumentException invalid) { state.error = invalid.getMessage(); return; }
        var operation = beginMutation(state);
        io.submitMutation(() -> loaded == null ? VaultConfiguration.create(config, operation) : VaultConfiguration.replace(loaded, config, operation), completion -> {
            finishMutation(state);
            if (!completion.succeeded()) { failure(state, completion.failure()); return; }
            if (!closed && catalog.identity() == vault && catalog.configuration() == loaded
                && (loaded != null || root.equals(ui.project.root()))) {
                acceptConfiguration(completion.value());
                if (ui.notesDialog == state) {
                    boolean overview = focusOverviewAfterConfiguration;
                    dismiss(); mode(true);
                    if (overview) ui.sidebar.activate(SidebarState.Content.NOTES);
                }
            } else if (!closed) host.notice("Saved notes configuration: " + config.configurationPath(), false);
            host.invalidate();
        });
    }
    private void acceptConfiguration(VaultConfiguration.Loaded loaded) {
        catalog.configuration(loaded);
        ui.notesAvailable = true; ui.notesAutomatic = loaded.configuration().automatic();
        // Initial expansion applies to a new context; changing the preference
        // must not change the user's current expansion or document focus.
        shownIdentity = catalog.identity(); shownRevision = -1;
    }
    private void applyProperties(NotesDialogs.State state, NotesDialogs.Draft draft) { applyProperties(state, draft, this::dismiss); }
    private void applyProperties(NotesDialogs.State state, NotesDialogs.Draft draft, Runnable accepted) {
        if (!currentDialog(state)) { state.error = "The note changed; reopen its properties"; return; }
        edit(dialogSource, value -> new NoteMetadata(draft.title(), draft.tags(), value.created(), value.modified(), draft.favorite(), draft.deleted(), draft.attachments()), accepted);
    }
    private boolean currentDialog(NotesDialogs.State state) {
        return !closed && ui.notesDialog == state && dialogVault == catalog.identity() && dialogSource != null
            && dialogTarget != null && host.owns(dialogSource) && dialogTarget.documentId().equals(dialogSource.document().documentId())
            && dialogTarget.revision() == dialogSource.view().model().revision() && Objects.equals(dialogBinding, dialogSource.document().binding());
    }
    private boolean current(TuiDocumentSession source, DocumentSnapshot snapshot, ResourceBinding binding, Object vault, long intent) {
        return !closed && catalog.identity() == vault && authorization == intent && host.owns(source)
            && snapshot.documentId().equals(source.document().documentId()) && snapshot.revision() == source.view().model().revision()
            && Objects.equals(binding, source.document().binding());
    }
    private <T> void perform(TuiDocumentSession source, DocumentSnapshot snapshot, ResourceBinding binding, Object vault, long intent,
                             PagedTextController.DetachedWork<T> work, Consumer<T> accepted) {
        text.executeInput(() -> {
            if (current(source, snapshot, binding, vault, intent)) text.perform(work, accepted);
        }, 128);
    }
    private void edit(TuiDocumentSession source, UnaryOperator<NoteMetadata> change, Runnable accepted) {
        if (ui.readingModeSetting) { host.notice("Reading mode: return to editing to change note properties", false); return; }
        Path path = sourcePath(source);
        if (!catalog.contains(path) || !host.owns(source) || source.document().io().busy()) { host.notice("The note is unavailable for editing", false); return; }
        DocumentSnapshot snapshot = source.document().snapshot(); Object vault = catalog.identity();
        ResourceBinding binding = source.document().binding(); long intent = authorization;
        NotesDialogs.State form = ui.notesDialog;
        perform(source, snapshot, binding, vault, intent, operation -> {
            var parsed = NotesCatalogController.read(snapshot, path, operation);
            if (!parsed.editableMetadata()) throw new IOException("Correct the YAML frontmatter in Source before changing properties");
            NotePatch patch = parsed.patch(change.apply(parsed.metadata()));
            return new ParsedEdit(NoteDocument.parse(patch.applyTo(parsed.raw()), path.getFileName().toString()), workspace(snapshot, parsed.raw(), patch));
        }, result -> {
            if (!current(source, snapshot, binding, vault, intent) || form != null && ui.notesDialog != form) return;
            var applied = source.document().applyWorkspaceEdit(result.edit());
            if (applied instanceof WorkspaceEditResult.Rejected) { if (form != null) form.error = "The note changed; reopen its properties"; else host.notice("The note changed; select it again", false); return; }
            var acceptedSource = new NotesCatalogController.Source(path, ((WorkspaceEditResult.Applied) applied).snapshot(),
                source.view().state().isDirty(), source.document().status().recoveryRevision());
            captured.put(source.document().documentId(), acceptedSource);
            catalog.prepared(acceptedSource, result.parsed(), System.nanoTime());
            if (form != null && dialogSource == source) {
                dialogTarget = source.document().commandTarget(source.viewId()); dialogBinding = source.document().binding();
            }
            updateInventory(System.nanoTime());
            accepted.run(); host.invalidate();
        });
    }
    static WorkspaceEdit workspace(DocumentSnapshot snapshot, String raw, NotePatch patch) {
        var edits = patch.edits().stream().map(edit -> new TextEdit(new TextRange(position(raw, edit.start()), position(raw, edit.end())), edit.text())).toList();
        return new WorkspaceEdit(snapshot.documentId(), snapshot.revision(), edits);
    }
    static TextPosition position(String raw, int offset) {
        if (offset < 0 || offset > raw.length()) throw new IllegalArgumentException("Invalid raw note offset");
        int line = 0, start = 0;
        for (int index = 0; index < offset; index++) if (raw.charAt(index) == '\n') { line++; start = index + 1; }
        return new TextPosition(line, offset - start);
    }
    private void attachments(NotesDialogs.Draft draft) {
        var state = NotesDialogs.State.attachments(draft.attachments().stream().map(name -> new NotesDialogs.Attachment(name, false, UiSymbols.label("Checking…"))).toList());
        show(state, dialogSource); inspectAttachments(state, draft.attachments());
    }
    private void inspectAttachments(NotesDialogs.State state, List<String> names) {
        if (io.busy() || catalog.configuration() == null) return;
        var config = catalog.configuration().configuration(); Object vault = catalog.identity();
        io.submit(() -> {
            var rows = new ArrayList<NotesDialogs.Attachment>();
            for (String name : names) {
                Path path;
                try { path = attachment(config, name); }
                catch (IOException invalid) { rows.add(new NotesDialogs.Attachment(name, false, invalid.getMessage())); continue; }
                boolean present = Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) && !Files.isSymbolicLink(path);
                rows.add(new NotesDialogs.Attachment(name, present, present ? "" : "File is missing"));
            }
            return List.copyOf(rows);
        }, completion -> {
            if (ui.notesDialog == state && catalog.identity() == vault) {
                if (completion.succeeded()) state.setAttachments(completion.value()); else state.error = completion.failure().getMessage();
                host.invalidate();
            }
        });
    }
    private void importAttachment(NotesDialogs.State state, String name) {
        if (name == null || name.isBlank() || io.busy()) return;
        if (ui.readingModeSetting) { state.error = "Reading mode: return to editing to add attachments"; return; }
        if (!currentDialog(state)) { state.error = "The note changed; reopen its attachments"; return; }
        Path source;
        try { source = Path.of(name); if (!source.isAbsolute()) source = catalog.configuration().configuration().root().resolve(source); }
        catch (IllegalArgumentException invalid) { state.error = "Invalid attachment path"; return; }
        Path input = source; var config = catalog.configuration().configuration(); Object vault = catalog.identity();
        var operations = ui.fileOperations; var files = new VaultFiles(operations);
        var operation = beginMutation(state); List<ExplorerFileController.Binding> bindings = host.bindings();
        io.submitMutation(() -> {
            var receipt = files.importAttachment(config, input, operation);
            return new ImportedAttachment(receipt, ExplorerFileController.reconcile(operations, input, () -> receipt.result(), bindings, null));
        }, completion -> {
            finishMutation(state);
            if (!completion.succeeded()) { failure(state, completion.failure()); return; }
            var receipt = completion.value().receipt();
            host.fileReceipt(completion.value().outcome());
            if (ui.notesDialog != state || catalog.identity() != vault || !receipt.result().succeeded()) return;
            attachmentChange(state, receipt.name(), true);
        });
    }
    private void attachmentChange(NotesDialogs.State state, String name, boolean add) {
        if (!currentDialog(state)) { state.error = "The note changed; reopen its attachments"; return; }
        var source = dialogSource;
        edit(source, value -> {
            var names = new ArrayList<>(value.attachments()); if (add && !names.contains(name)) names.add(name); if (!add) names.remove(name);
            return new NoteMetadata(value.title(), value.tags(), value.created(), value.modified(), value.favorited(), value.deleted(), names);
        }, () -> {
            var names = new ArrayList<>(state.draft().attachments()); if (add && !names.contains(name)) names.add(name); if (!add) names.remove(name);
            inspectAttachments(state, names);
        });
    }
    private static Path attachment(VaultConfiguration config, String name) throws IOException {
        Path path = attachmentPath(config, name);
        for (Path at = config.root(); !at.equals(path);) {
            Path suffix = at.relativize(path); if (suffix.getNameCount() == 0) break; at = at.resolve(suffix.getName(0));
            if (Files.isSymbolicLink(at)) throw new IOException("Attachment symlinks are not supported");
        }
        return path;
    }
    private static Path attachmentPath(VaultConfiguration config, String name) throws IOException {
        Path relative;
        try { relative = Path.of(name); } catch (IllegalArgumentException invalid) { throw new IOException("Invalid attachment name"); }
        if (name.isBlank() || relative.isAbsolute() || relative.normalize().startsWith("..") || name.indexOf('\\') >= 0
            || name.indexOf(':') >= 0) throw new IOException("Attachment is outside this folder");
        Path path = config.attachmentsRoot().resolve(relative).normalize();
        if (!path.startsWith(config.attachmentsRoot()) || path.equals(config.attachmentsRoot())) throw new IOException("Attachment is outside this folder");
        return path;
    }
    private void openAttachment(NotesDialogs.State state, String name) {
        if (io.busy()) return; var config = catalog.configuration().configuration();
        io.submit(() -> {
            Path path = attachment(config, name);
            if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Attachment file is missing");
            new ProcessBuilder("xdg-open", path.toString()).redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
            return path;
        }, completion -> { if (!completion.succeeded() && ui.notesDialog == state) state.error = "Cannot open attachment: " + completion.failure().getMessage(); host.invalidate(); });
    }
    private void insertLink(NotesDialogs.State state, String name) {
        if (ui.readingModeSetting) { state.error = "Reading mode: return to editing to insert a link"; return; }
        if (!currentDialog(state)) { state.error = "The note changed; reopen its attachments"; return; }
        var source = dialogSource;
        var config = catalog.configuration().configuration(); Path note = sourcePath(source);
        if (note == null) return;
        // Lexical link creation performs no disk access and never changes the physical attachment.
        Path target;
        try { target = attachmentPath(config, name); } catch (IOException invalid) { state.error = invalid.getMessage(); return; }
        String relative = note.getParent().relativize(target).toString().replace('\\', '/');
        String destination = java.net.URLEncoder.encode(relative, java.nio.charset.StandardCharsets.UTF_8).replace("+", "%20").replace("%2F", "/");
        String label = dev.tuiframe.text.TerminalPlainText.singleLine(name).replace("\\", "\\\\").replace("[", "\\[").replace("]", "\\]");
        String extension = name.toLowerCase(java.util.Locale.ROOT);
        String link = (extension.matches(".*\\.(png|jpg|jpeg|gif|webp|svg|bmp)$") ? "!" : "") + "[" + label + "](" + destination + ")";
        var outcome = source.document().execute(dialogTarget, new DocumentCommand.Paste(link));
        if (outcome instanceof DocumentCommandResult.Applied) { dismiss(); host.focus(source); }
        else state.error = "The note or insertion position changed; reopen its attachments";
    }
    private void delete(NotesDialogs.State state) {
        if (io.busy() || deleteTarget == null) return;
        if (host.sources().stream().anyMatch(source -> deleteTarget.path().equals(sourcePath(source))
            && source.view().state().isDirty())) { state.error = "Save or discard this note's changes before permanent deletion"; return; }
        var target = deleteTarget; var config = catalog.configuration().configuration(); var operations = ui.fileOperations;
        var files = new VaultFiles(operations); var bindings = host.bindings(); Object vault = catalog.identity();
        var operation = beginMutation(state);
        io.submitMutation(() -> ExplorerFileController.reconcile(operations, target.path(), () -> files.delete(config, target, operation), bindings, null), completion -> {
            finishMutation(state);
            if (!completion.succeeded()) { failure(state, completion.failure()); return; }
            host.fileReceipt(completion.value());
            if (!closed && catalog.identity() == vault) catalog.refresh(target.path());
            if (ui.notesDialog == state && completion.value().result().succeeded()) dismiss();
        });
    }
    private StorageOperation beginMutation(NotesDialogs.State state) {
        state.busy = true; state.error = null; mutation = new StorageOperation(StorageOperation.Phase.STAGING); host.invalidate(); return mutation;
    }
    private void finishMutation(NotesDialogs.State state) { state.busy = false; mutation = null; host.invalidate(); }
    private void failure(NotesDialogs.State state, IOException failure) {
        if (ui.notesDialog == state) state.error = failure.getMessage();
        else if (!closed) host.notice(failure.getMessage(), true);
        host.invalidate();
    }
    void cancel() {
        authorization++;
        if (mutation != null) mutation.requestCancellation();
        dismiss();
    }
    private void dismiss() { ui.notesDialog = null; dialogSource = null; dialogTarget = null; dialogBinding = null; deleteTarget = null; dialogVault = null; host.modal(false); host.invalidate(); }
    long nanosUntilWakeup(long now) { return TerminalEditorApp.earlierDeadline(catalog.nanosUntilWakeup(now), search.nanosUntilWakeup(now)); }
    boolean ready() { return catalog.ready(); }
    @Override public void close() {
        closed = true; authorization++; if (mutation != null) mutation.requestCancellation();
        search.close(); catalog.close(); captured.clear(); ui.notesDialog = null;
    }
}
