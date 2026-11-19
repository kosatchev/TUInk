package dev.tuink.compat;

import dev.tuink.notes.NoteDocument;
import dev.tuink.notes.NoteGroups;
import dev.tuink.notes.NotesSearch;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** External API consumer: YAML implementation classes are absent from the compilation classpath. */
public final class PortableNotesApiProbe {
    public static void main(String[] args) {
        String raw = "\uFEFF---\r\ntitle: 'Привет 😀'\r\ntags: [Java/IO, Java/JVM]\r\ncustom: retained # comment\r\n---\r\n# Body\r\nТекст 😀\r\n";
        var parsed = NoteDocument.parse(raw, "fallback.md");
        require(parsed.editableMetadata() && parsed.effectiveTitle().equals("Привет 😀"));
        String updated = parsed.patchModified(Instant.parse("2026-11-13T00:00:00Z")).applyTo(raw);
        require(updated.contains("custom: retained # comment\r\n") && updated.endsWith("# Body\r\nТекст 😀\r\n"));
        var grouped = NoteGroups.build(List.of(new NoteGroups.Note("one", parsed.effectiveTitle(), parsed.metadata(), null)), NoteGroups.Sort.TITLE, false);
        require(grouped.count(new NoteGroups.Scope(NoteGroups.Group.TAGS, "Java")) == 1);
        var events = new ArrayList<NotesSearch.Event>();
        NotesSearch.run(new NotesSearch.Request("привет", false, 10), List.of(new NotesSearch.Source() {
            public String id() { return "one"; }
            public NotesSearch.Input read(NotesSearch.Control control) { control.checkpoint(); return new NotesSearch.Input(parsed, "revision"); }
        }), () -> false, events::add);
        require(events.stream().filter(NotesSearch.Matches.class::isInstance).map(NotesSearch.Matches.class::cast)
            .flatMap(batch -> batch.hits().stream()).anyMatch(hit -> hit.kind() == NotesSearch.Kind.TITLE));
        require(events.get(events.size() - 1) instanceof NotesSearch.Finished finished && finished.outcome() == NotesSearch.Outcome.COMPLETE);
        System.out.println("PASS: portable Notes API on Java " + System.getProperty("java.specification.version"));
    }
    private static void require(boolean condition) { if (!condition) throw new AssertionError("Portable Notes contract"); }
}
