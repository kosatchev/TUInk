package dev.tuink.workbench.presentation;

import dev.tuink.editor.document.DocumentId;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** Document-owned loss events survive dismissing their frontend notice until an accepted Save. */
public final class ResourceLosses<R> {
    public record Event<R>(R resource, String reason, Object scopeId, boolean dismissed) {}
    private final Map<DocumentId, Event<R>> events = new HashMap<>();
    public void show(DocumentId document, R resource, String reason) {
        Objects.requireNonNull(document); Objects.requireNonNull(resource); Objects.requireNonNull(reason);
        var previous = events.get(document);
        if (previous == null || !previous.resource().equals(resource)) events.put(document, new Event<>(resource, reason, new Object(), false));
    }
    public Event<R> event(DocumentId document) { return document == null ? null : events.get(document); }
    public boolean visible(DocumentId document) { var event = event(document); return event != null && !event.dismissed(); }
    public boolean hasUnsavedRemoval(DocumentId document) { return event(document) != null; }
    public void dismiss(DocumentId document) {
        var event = events.get(document);
        if (event != null) events.put(document, new Event<>(event.resource(), event.reason(), event.scopeId(), true));
    }
    public void saved(DocumentId document) { events.remove(document); }
    public void retain(Set<DocumentId> documents) { events.keySet().retainAll(documents); }
    public Set<Object> scopeIds() { return events.values().stream().map(Event::scopeId).collect(Collectors.toUnmodifiableSet()); }
}
