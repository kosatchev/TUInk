package dev.tuink.notes;

import static org.junit.jupiter.api.Assertions.*;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class NoteGroupsTest {
    @Test void maximumDepthFreezesEveryScopeWithSortedImmutableMembershipAndOrderedSiblings() {
        String path = String.join("/", java.util.Collections.nCopies(NoteMetadata.MAX_TAG_LEVELS, "Nested"));
        var a = note("a", List.of(path), false, false);
        var z = note("z", List.of(path), false, false);
        var side = note("side", List.of("Other/Z", "Other/A"), false, false);
        for (boolean descending : List.of(false, true)) {
            var groups = NoteGroups.build(List.of(z, side, a), NoteGroups.Sort.TITLE, descending);
            assertEquals(NoteMetadata.MAX_TAG_LEVELS + 3, groups.tagCount());
            assertEquals(List.of("Nested", "Other"), groups.tags().stream().map(NoteGroups.Tag::label).toList());
            assertEquals(List.of("A", "Z"), groups.tags().get(1).children().stream().map(NoteGroups.Tag::label).toList());
            List<String> expected = descending ? List.of("z", "a") : List.of("a", "z");
            var tag = groups.tags().get(0);
            for (int level = 1; level <= NoteMetadata.MAX_TAG_LEVELS; level++) {
                assertEquals(level, tag.path().split("/").length);
                assertEquals(expected, tag.notes().stream().map(NoteGroups.Note::id).toList());
                assertEquals(tag.notes(), groups.members(new NoteGroups.Scope(NoteGroups.Group.TAGS, tag.path())));
                assertThrows(UnsupportedOperationException.class, tag.notes()::clear);
                assertThrows(UnsupportedOperationException.class, tag.children()::clear);
                assertEquals(level == NoteMetadata.MAX_TAG_LEVELS ? 0 : 1, tag.children().size());
                if (!tag.children().isEmpty()) tag = tag.children().get(0);
            }
        }
    }

    @Test void fourGroupsCountUniqueActiveNotesAndExcludeTrashTags() {
        var android = note("android", List.of("Android"), false, false);
        var maven = note("maven", List.of("Обучение", "Java", "Java"), true, false);
        var markdown = note("markdown", List.of("Разработка"), true, false);
        var yii = note("yii", List.of("Разработка", "Deleted only"), true, true);
        var groups = NoteGroups.build(List.of(android, maven, maven, markdown, yii), NoteGroups.Sort.MODIFIED, true);

        assertEquals(3, groups.count(NoteGroups.Scope.all()));
        assertEquals(2, groups.count(scope(NoteGroups.Group.FAVORITE)));
        assertEquals(4, groups.count(scope(NoteGroups.Group.TAGS)));
        assertEquals(1, groups.count(scope(NoteGroups.Group.TRASH)));
        assertEquals(Set.of("yii"), groups.ids(scope(NoteGroups.Group.TRASH)));
        assertTrue(groups.members(new NoteGroups.Scope(NoteGroups.Group.TAGS, "Deleted only")).isEmpty());
    }

    @Test void tagBranchesUseSegmentsPreserveCaseAndDeduplicateDescendantMembership() {
        var nested = note("nested", List.of("Work/Java", "Work/Java/JVM", "Work/TUInk"), false, false);
        var script = note("script", List.of("JavaScript"), false, false);
        var java = note("java", List.of("Java", "java"), false, false);
        var groups = NoteGroups.build(List.of(nested, script, java), NoteGroups.Sort.TITLE, false);

        assertEquals(Set.of("nested"), groups.ids(new NoteGroups.Scope(NoteGroups.Group.TAGS, "Work")));
        assertEquals(Set.of("nested"), groups.ids(new NoteGroups.Scope(NoteGroups.Group.TAGS, "Work/Java")));
        assertEquals(Set.of("java"), groups.ids(new NoteGroups.Scope(NoteGroups.Group.TAGS, "Java")));
        assertEquals(Set.of("java"), groups.ids(new NoteGroups.Scope(NoteGroups.Group.TAGS, "java")));
        assertEquals(List.of("Java", "JavaScript", "Work", "java"), groups.tags().stream().map(NoteGroups.Tag::label).toList());
        assertEquals(7, groups.tagCount());
    }

    @Test void sortingUsesModifiedThenFileTimeAndKeepsMissingDatesLastInBothDirections() {
        Instant earlier = Instant.parse("2020-01-01T00:00:00Z"), later = earlier.plusSeconds(10);
        var dated = new NoteGroups.Note("dated", "Dated", new NoteMetadata(null, List.of(), null, earlier, false, false, List.of()), later.plusSeconds(1));
        var fallback = new NoteGroups.Note("fallback", "Fallback", NoteMetadata.empty(), later);
        var missing = new NoteGroups.Note("missing", "Missing", NoteMetadata.empty(), null);
        assertEquals(List.of("fallback", "dated", "missing"), ids(NoteGroups.build(List.of(missing, dated, fallback), NoteGroups.Sort.MODIFIED, true)));
        assertEquals(List.of("dated", "fallback", "missing"), ids(NoteGroups.build(List.of(missing, dated, fallback), NoteGroups.Sort.MODIFIED, false)));
    }

    @Test void anExcludedNoteEnteringFavoriteChangesTheSelectedInventoryWithoutMutatingOldSnapshot() {
        var previous = NoteGroups.build(List.of(note("a", List.of(), true, false), note("b", List.of(), false, false)), NoteGroups.Sort.TITLE, false);
        var next = NoteGroups.build(List.of(note("a", List.of(), true, false), note("b", List.of(), true, false)), NoteGroups.Sort.TITLE, false);
        assertEquals(Set.of("a"), previous.ids(scope(NoteGroups.Group.FAVORITE)));
        assertEquals(Set.of("a", "b"), next.ids(scope(NoteGroups.Group.FAVORITE)));
        assertEquals(previous.ids(NoteGroups.Scope.all()), next.ids(NoteGroups.Scope.all()));
        assertThrows(UnsupportedOperationException.class, () -> next.members(NoteGroups.Scope.all()).clear());
        assertThrows(IllegalArgumentException.class, () -> new NoteGroups.Scope(NoteGroups.Group.ALL, "Java"));
    }

    private static NoteGroups.Scope scope(NoteGroups.Group group) { return new NoteGroups.Scope(group, ""); }
    private static NoteGroups.Note note(String id, List<String> tags, boolean favorite, boolean deleted) {
        return new NoteGroups.Note(id, id, new NoteMetadata(null, tags, null, null, favorite, deleted, List.of()), null);
    }
    private static List<String> ids(NoteGroups.Snapshot groups) { return groups.members(NoteGroups.Scope.all()).stream().map(NoteGroups.Note::id).toList(); }
}
