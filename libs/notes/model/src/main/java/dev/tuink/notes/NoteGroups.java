package dev.tuink.notes;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/** Immutable catalog grouping shared by Notes presentation and selected-source search. */
public final class NoteGroups {
    public enum Group { ALL, FAVORITE, TAGS, TRASH }
    public enum Sort { TITLE, CREATED, MODIFIED }
    public record Scope(Group group, String tag) {
        public Scope {
            Objects.requireNonNull(group, "group");
            tag = tag == null ? "" : tag;
            if (group != Group.TAGS && !tag.isEmpty()) throw new IllegalArgumentException("Only a tag scope has a tag path");
        }
        public static Scope all() { return new Scope(Group.ALL, ""); }
    }
    public record Note(String id, String title, NoteMetadata metadata, Instant fileModified) {
        public Note {
            Objects.requireNonNull(id, "id"); Objects.requireNonNull(title, "title"); Objects.requireNonNull(metadata, "metadata");
        }
        public Instant modified() { return metadata.modified() == null ? fileModified : metadata.modified(); }
    }
    public record Tag(String path, String label, List<Tag> children, List<Note> notes) {
        public Tag { children = List.copyOf(children); notes = List.copyOf(notes); }
    }
    public static final class Snapshot {
        private final Map<Scope, List<Note>> members;
        private final List<Tag> tags;
        private final int tagCount;
        private Snapshot(Map<Scope, List<Note>> members, List<Tag> tags, int tagCount) {
            this.members = Map.copyOf(members); this.tags = List.copyOf(tags); this.tagCount = tagCount;
        }
        public List<Note> members(Scope scope) { return members.getOrDefault(Objects.requireNonNull(scope), List.of()); }
        public Set<String> ids(Scope scope) { return members(scope).stream().map(Note::id).collect(Collectors.toUnmodifiableSet()); }
        public int count(Scope scope) { return scope.group() == Group.TAGS && scope.tag().isEmpty() ? tagCount : members(scope).size(); }
        public List<Tag> tags() { return tags; }
        public int tagCount() { return tagCount; }
    }
    private static final class Branch {
        final String path, label;
        final TreeMap<String, Branch> children = new TreeMap<>();
        final LinkedHashMap<String, Note> notes = new LinkedHashMap<>();
        Branch(String path, String label) { this.path = path; this.label = label; }
    }
    private static final class PendingTag {
        final Branch branch;
        final Iterator<Branch> remaining;
        final ArrayList<Tag> children = new ArrayList<>();
        final List<Note> notes;
        PendingTag(Branch branch, List<Note> notes) {
            this.branch = branch; this.notes = notes; remaining = branch.children.values().iterator();
        }
    }
    private NoteGroups() {}

    public static Snapshot build(List<Note> observations, Sort sort, boolean descending) {
        Objects.requireNonNull(sort, "sort");
        LinkedHashMap<String, Note> unique = new LinkedHashMap<>();
        for (Note note : List.copyOf(observations)) unique.put(note.id(), note);
        Comparator<Note> order = order(sort, descending);
        List<Note> active = unique.values().stream().filter(note -> !note.metadata().deleted()).sorted(order).toList();
        Map<Scope, List<Note>> members = new LinkedHashMap<>();
        members.put(Scope.all(), active);
        members.put(new Scope(Group.FAVORITE, ""), active.stream().filter(note -> note.metadata().favorited()).toList());
        members.put(new Scope(Group.TRASH, ""), unique.values().stream().filter(note -> note.metadata().deleted()).sorted(order).toList());
        Branch root = new Branch("", "");
        LinkedHashMap<String, Note> tagged = new LinkedHashMap<>();
        for (Note note : active) for (String tag : new HashSet<>(note.metadata().tags())) {
            if (tag.isBlank()) continue;
            String[] segments = tag.split("/", -1);
            if (java.util.Arrays.stream(segments).anyMatch(String::isBlank)) continue;
            tagged.put(note.id(), note);
            Branch parent = root;
            for (String segment : segments) {
                String path = parent.path.isEmpty() ? segment : parent.path + "/" + segment;
                Branch next = parent.children.computeIfAbsent(segment, ignored -> new Branch(path, segment));
                next.notes.put(note.id(), note); parent = next;
            }
        }
        members.put(new Scope(Group.TAGS, ""), tagged.values().stream().sorted(order).toList());
        List<Tag> tags = freeze(root, members, order);
        int tagCount = members.size() - Group.values().length;
        return new Snapshot(members, tags, tagCount);
    }
    private static List<Tag> freeze(Branch root, Map<Scope, List<Note>> members, Comparator<Note> order) {
        // An explicit postorder stack also keeps native recursive inlining bounded.
        ArrayDeque<PendingTag> pending = new ArrayDeque<>();
        pending.push(new PendingTag(root, List.of()));
        while (true) {
            PendingTag current = pending.peek();
            if (current.remaining.hasNext()) {
                Branch child = current.remaining.next();
                ArrayList<Note> sorted = new ArrayList<>(child.notes.values());
                sorted.sort(order);
                List<Note> notes = List.copyOf(sorted);
                members.put(new Scope(Group.TAGS, child.path), notes);
                pending.push(new PendingTag(child, notes));
            } else {
                pending.pop();
                if (pending.isEmpty()) return List.copyOf(current.children);
                pending.peek().children.add(new Tag(current.branch.path, current.branch.label, current.children, current.notes));
            }
        }
    }
    private static Comparator<Note> order(Sort sort, boolean descending) {
        Comparator<Note> comparator;
        if (sort == Sort.TITLE) {
            comparator = Comparator.comparing(Note::title, String.CASE_INSENSITIVE_ORDER);
            if (descending) comparator = comparator.reversed();
        } else {
            Comparator<Instant> dates = descending ? Comparator.reverseOrder() : Comparator.naturalOrder();
            comparator = Comparator.comparing(sort == Sort.CREATED ? note -> note.metadata().created() : Note::modified,
                Comparator.nullsLast(dates));
        }
        return comparator.thenComparing(Note::title).thenComparing(Note::id);
    }
}
