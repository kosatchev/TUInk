package dev.tuink.workbench.jvm.notes;

import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.search.SearchOptions;
import dev.tuink.notes.NoteDocument;
import dev.tuink.notes.NoteGroups.Scope;
import dev.tuink.notes.NotesSearch;
import dev.tuink.workbench.notes.NotesSearchController;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Captures live notes and coordinates inventory versions, membership and honest search coverage. */
public final class NotesInventoryCoordinator implements AutoCloseable {
    /** Transient owner-thread access. Only the captured immutable Source reaches catalog workers. */
    public interface LiveDocument {
        DocumentId id();
        Path path();
        long revision();
        boolean dirty();
        long stateRevision();
        DocumentSnapshot snapshot();
        int firstChangedLineSince(long revision);
    }
    private final NotesCatalogController catalog;
    private final NotesSearchController search;
    private final Runnable revokeNavigation;
    private final Map<DocumentId, NotesCatalogController.Source> captured = new LinkedHashMap<>();
    private Map<String, Object> versions = Map.of();
    private Set<Scope> scopes;
    private long membershipRevision, inventoryRevision = -1;
    private Object inventoryVault;

    public NotesInventoryCoordinator(NotesCatalogController catalog, NotesSearchController search, Runnable revokeNavigation) {
        this.catalog = Objects.requireNonNull(catalog); this.search = Objects.requireNonNull(search);
        this.revokeNavigation = Objects.requireNonNull(revokeNavigation);
    }
    public void open(Path root, long now) {
        captured.clear(); versions = Map.of(); scopes = null; inventoryRevision = -1; inventoryVault = null;
        catalog.open(root);
        search.inventory(catalog.identity(), ++membershipRevision, List.of(), now); search.stop();
    }
    public boolean collect(List<? extends LiveDocument> documents, long now) {
        boolean changed = catalog.collect(now);
        var next = new LinkedHashMap<DocumentId, NotesCatalogController.Source>();
        for (var document : documents) {
            var id = document.id(); var path = document.path();
            if (!catalog.contains(path) || next.containsKey(id)) continue;
            long revision = document.revision(), stateRevision = document.stateRevision();
            boolean dirty = document.dirty();
            long metadataBase = catalog.parsedRevision(path, id);
            int firstChanged = metadataBase < 0 ? 0 : document.firstChangedLineSince(metadataBase);
            var previous = captured.get(id);
            var source = previous != null && previous.path().equals(path.toAbsolutePath().normalize())
                && previous.snapshot().revision() == revision && previous.dirty() == dirty && previous.stateRevision() == stateRevision ? previous
                : new NotesCatalogController.Source(path, document.snapshot(), dirty, stateRevision, metadataBase, firstChanged);
            next.put(id, source);
        }
        captured.clear(); captured.putAll(next);
        catalog.sources(List.copyOf(captured.values()), now);
        return changed;
    }
    public void prepared(NotesCatalogController.Source source, NoteDocument parsed, long now) {
        captured.put(source.snapshot().documentId(), source); catalog.prepared(source, parsed, now);
    }
    public long membershipRevision() { return membershipRevision; }
    public Set<Scope> scopes() { return scopes; }
    public void resetSelection() { inventoryRevision = -1; scopes = null; }
    public void update(boolean active, boolean published, Set<Scope> selected, String query, SearchOptions options, long now) {
        var selectedScopes = Set.copyOf(selected);
        if (!active || !published || inventoryRevision == catalog.revision()
            && inventoryVault == catalog.identity() && Objects.equals(scopes, selectedScopes)) return;
        var inputs = catalog.searchSources(selectedScopes);
        var nextVersions = new LinkedHashMap<String, Object>();
        for (var input : inputs) nextVersions.put(input.id(), catalog.note(Path.of(input.id())).version());
        boolean membership = !Objects.equals(scopes, selectedScopes) || !versions.keySet().equals(nextVersions.keySet());
        boolean contents = !nextVersions.equals(versions);
        if (membership) revokeNavigation.run();
        search.inventory(catalog.identity(), membership ? ++membershipRevision : membershipRevision, inputs, now);
        if (!membership && contents) search.changed(query, options, now);
        versions = Map.copyOf(nextVersions); scopes = selectedScopes;
        inventoryRevision = catalog.revision(); inventoryVault = catalog.identity();
    }
    public boolean collectSearch(boolean active, boolean published, Set<Scope> selected, String query, SearchOptions options, long now) {
        boolean uncertain = active && catalog.membershipPending();
        if (uncertain) search.freezeCoverage();
        update(active, published, selected, query, options, now);
        if (uncertain) search.freezeCoverage(); else if (active) search.resumeCoverage(now);
        return search.collect(now);
    }
    public NotesSearchController.State observation() {
        var observed = search.state();
        if (catalog.complete() || observed.finished() == null || observed.finished().outcome() != NotesSearch.Outcome.COMPLETE) return observed;
        var finished = observed.finished();
        return new NotesSearchController.State(observed.query(), observed.caseSensitive(), observed.generation(), observed.resultGeneration(),
            observed.membershipRevision(), observed.pending(), observed.running(), observed.stale(), observed.hits(), observed.issues(), observed.progress(),
            new NotesSearch.Finished(NotesSearch.Outcome.PARTIAL, finished.notes(), finished.matchingNotes(), finished.matches(), finished.skipped(),
                "Notes inventory is incomplete"), observed.error(), observed.options());
    }
    @Override public void close() { search.close(); catalog.close(); captured.clear(); versions = Map.of(); scopes = null; }
}
