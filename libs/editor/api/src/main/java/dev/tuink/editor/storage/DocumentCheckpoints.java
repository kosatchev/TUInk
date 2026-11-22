package dev.tuink.editor.storage;

import dev.tuink.editor.document.ImmutableLineSource;
import java.time.Instant;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;

/** Bounded session-only pins over the same immutable text used by editing and Undo. No storage I/O. */
public final class DocumentCheckpoints {
    public static final int MAX_ENTRIES = 128;
    public static final long MAX_ADDITIONAL_BYTES = 32L * 1024 * 1024;
    public enum Kind { OPENED, SAVED }
    public record Entry(long id, ImmutableLineSource text, DocumentFileMetadata metadata,
                        ResourceBinding binding, Kind kind, Instant createdAt,
                        long previousId, long derivedFromId, ContentFingerprint fingerprint) {
        public Entry {
            Objects.requireNonNull(text); Objects.requireNonNull(metadata); Objects.requireNonNull(binding);
            Objects.requireNonNull(kind); Objects.requireNonNull(createdAt);
            if (id < 1 || previousId < 0 || previousId >= id || derivedFromId < 0 || derivedFromId >= id
                || text.lineCount() < 1 || !metadata.isCompatibleWithLineCount(text.lineCount()))
                throw new IllegalArgumentException("Invalid document checkpoint");
        }
        public String label() { return "L" + id; }
    }
    private record Part(Object identity, long bytes) {}
    private record Retained(Entry entry, List<Part> parts, Object namespace, long stateId) {}
    private Thread owner;
    private List<Retained> retained = List.of();
    private List<Entry> entries = List.of();
    private boolean enabled, limited;
    private long nextId, lastAttemptId, revision;
    private Object stateNamespace;
    private long stateId = -1, originId;
    private final LinkedHashMap<Long, Long> origins = new LinkedHashMap<>();
    private static final int MAX_STATES = 1024;

    /** Captures only opaque state identity; no document, view or text is retained here. */
    public void observeState(Object namespace, long id) {
        requireOwner();
        if (stateNamespace != namespace) { origins.clear(); originId = 0; stateId = -1; stateNamespace = namespace; }
        if (stateId != id) { stateId = id; originId = enabled ? originFor(id) : 0; }
    }
    /** New edits inherit their source; Undo/Redo resolves the restored state's source independently. */
    public void transition(Object namespace, long before, long after, boolean restored) {
        if (!enabled) return;
        requireOwner();
        try {
            if (stateNamespace != namespace) observeState(namespace, before);
            long origin = restored ? originFor(after) : stateId == before ? originId : originFor(before);
            stateId = after; originId = origin;
            remember(after, origin);
        } catch (OutOfMemoryError unavailable) { originId = 0; origins.clear(); failed(); }
    }
    private long originFor(long id) {
        Long known = origins.get(id); if (known != null) return known;
        for (int i = retained.size() - 1; i >= 0; i--) {
            var value = retained.get(i);
            if (value.namespace() == stateNamespace && value.stateId() == id) return value.entry().id();
        }
        return 0;
    }
    private void remember(long id, long origin) {
        if (id < 0 || stateNamespace == null) return;
        origins.put(id, origin);
        if (origins.size() > MAX_STATES) origins.remove(origins.keySet().iterator().next());
    }
    /** Retained Preview can prove a shared captured state; unknown provenance stays unknown. */
    public void observeDetached(ImmutableLineSource text, DocumentFileMetadata metadata) {
        requireOwner(); stateNamespace = null; stateId = -1; originId = 0; origins.clear();
        for (int i = entries.size() - 1; i >= 0; i--) {
            var entry = entries.get(i);
            if (entry.text().contentIdentity() == text.contentIdentity() && sameFormat(entry.metadata(), metadata)) {
                originId = entry.id(); break;
            }
        }
    }
    private static boolean sameFormat(DocumentFileMetadata a, DocumentFileMetadata b) {
        return a == b || a.charset().equals(b.charset()) && a.bomKind() == b.bomKind()
            && a.defaultLineSeparator().equals(b.defaultLineSeparator()) && a.lineSeparators() == b.lineSeparators();
    }
    public Entry previous(Entry entry) {
        requireOwner();
        for (var value : entries) if (value.id() == entry.previousId()) return value;
        return null;
    }
    private String failure = "";

    public boolean enabled() { requireOwner(); return enabled; }
    public long revision() { requireOwner(); return revision; }
    public List<Entry> entries() { requireOwner(); return entries; }
    public boolean limited() { requireOwner(); return limited; }
    public String failure() { requireOwner(); return failure; }
    public void enabled(boolean value) {
        requireOwner();
        if (enabled == value) return;
        if (value && owner == null) owner = Thread.currentThread();
        enabled = value;
        if (!value) { retained = List.of(); entries = List.of(); limited = false; failure = ""; lastAttemptId = originId = 0; origins.clear(); }
        revision++;
    }
    public void restart() {
        if (!enabled) return;
        requireOwner(); retained = List.of(); entries = List.of(); limited = false; failure = ""; lastAttemptId = originId = 0; origins.clear(); revision++;
    }
    public void allocationFailure() {
        requireOwner();
        if (enabled && nextId < Long.MAX_VALUE) lastAttemptId = ++nextId;
        failed();
    }
    private void failed() {
        failure = "Local history could not retain this version: memory limit"; revision++;
    }
    /** Best-effort publication: optional history must never turn an already successful Save into failure. */
    public void capture(ImmutableLineSource text, DocumentFileMetadata metadata, ResourceBinding binding, Kind kind) {
        requireOwner(); if (!enabled) return;
        long previous = lastAttemptId;
        if (nextId == Long.MAX_VALUE) { failed(); return; }
        long id = ++nextId; lastAttemptId = id;
        try {
            ContentFingerprint fingerprint = kind == Kind.SAVED && binding.version() != null ? binding.version().contentFingerprint() : null;
            // Only injective Unicode encodings prove equality of the editor's logical text.
            // Byte identity is still exposed for other encodings without merging their roots.
            boolean unicode = metadata.charset().equals(java.nio.charset.StandardCharsets.UTF_8)
                || metadata.charset().equals(java.nio.charset.StandardCharsets.UTF_16LE)
                || metadata.charset().equals(java.nio.charset.StandardCharsets.UTF_16BE);
            if (fingerprint != null && unicode) for (var value : retained) {
                var old = value.entry();
                if (fingerprint.equals(old.fingerprint()) && old.metadata().charset().equals(metadata.charset())
                    && old.metadata().bomKind() == metadata.bomKind() && old.text().lineCount() == text.lineCount()) {
                    text = old.text(); break;
                }
            }
            var parts = new ArrayList<Part>(); var seen = new IdentityHashMap<Object, Boolean>();
            for (var span : text.spans()) {
                Object identity = span.source().contentIdentity();
                if (seen.put(identity, Boolean.TRUE) == null)
                    parts.add(new Part(identity, span.source().retainedContentBytes()));
            }
            var entry = new Entry(id, text, metadata, binding, kind, Instant.now(), previous, originId, fingerprint);
            var next = new ArrayList<>(retained); next.add(new Retained(entry, List.copyOf(parts), stateNamespace, stateId));
            boolean pruned = limited;
            while (next.size() > MAX_ENTRIES || next.size() > 1 && additionalBytes(next) > MAX_ADDITIONAL_BYTES) {
                next.remove(0); pruned = true;
            }
            var kept = List.copyOf(next); var values = kept.stream().map(Retained::entry).toList();
            remember(stateId, id);
            retained = kept; entries = values; originId = stateNamespace == null ? 0 : id; limited = pruned; failure = ""; revision++;
        } catch (OutOfMemoryError | ArithmeticException unavailable) {
            failed();
        }
    }
    /** Transfers pins between live Source and retained Preview owners without copying text or Undo. */
    public void inherit(DocumentCheckpoints previous) {
        requireOwner(); previous.requireOwner();
        if (!previous.enabled || !retained.isEmpty()) return;
        if (owner == null) owner = Thread.currentThread();
        enabled = true; retained = previous.retained; entries = previous.entries;
        nextId = previous.nextId; lastAttemptId = previous.lastAttemptId;
        stateNamespace = null; stateId = -1; originId = 0; origins.clear();
        limited = previous.limited; failure = previous.failure; revision++;
    }
    private static long additionalBytes(List<Retained> versions) {
        var current = new IdentityHashMap<Object, Boolean>();
        for (var part : versions.get(versions.size() - 1).parts()) current.put(part.identity(), Boolean.TRUE);
        var seen = new IdentityHashMap<Object, Boolean>(); long total = 0;
        for (var version : versions) {
            long structure = 256L + 96L * version.parts().size();
            if (total > MAX_ADDITIONAL_BYTES - structure) return Long.MAX_VALUE;
            total += structure;
            for (var part : version.parts()) if (!current.containsKey(part.identity())
                && seen.put(part.identity(), Boolean.TRUE) == null) {
                if (part.bytes() < 0 || part.bytes() > MAX_ADDITIONAL_BYTES - total) return Long.MAX_VALUE;
                total += part.bytes();
            }
        }
        return total;
    }
    private void requireOwner() {
        if (owner != null && Thread.currentThread() != owner) throw new IllegalStateException("Checkpoint history belongs to its document owner");
    }
}
