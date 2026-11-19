package dev.tuink.notes;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class NoteMetadataTest {
    @Test void sixtyFourTagLevelsAreAcceptedAndGroupingRemainsWithinTheSameBound() {
        String tag = "Level/".repeat(NoteMetadata.MAX_TAG_LEVELS - 1) + "Leaf";
        assertTrue(NoteMetadata.validTagDepth(tag));
        var metadata = new NoteMetadata("Title", List.of(tag), null, null, false, false, List.of());
        var note = new NoteGroups.Note("note", "Title", metadata, null);
        var groups = NoteGroups.build(List.of(note), NoteGroups.Sort.TITLE, false);
        assertEquals(NoteMetadata.MAX_TAG_LEVELS, groups.tagCount());
        assertEquals(List.of(note), groups.members(new NoteGroups.Scope(NoteGroups.Group.TAGS, tag)));
    }

    @ParameterizedTest @ValueSource(ints = {65, 4096})
    void generatedMetadataRejectsAnUnsupportedTagDepthBeforeGrouping(int levels) {
        String tag = "x/".repeat(levels - 1) + "x";
        assertFalse(NoteMetadata.validTagDepth(tag));
        assertThrows(IllegalArgumentException.class,
            () -> new NoteMetadata("Title", List.of(tag), null, null, false, false, List.of()));
    }

    @Test void theHierarchyBoundDoesNotApplyToAttachmentsOrChangeLexicalTagValidation() {
        String attachment = "folder/".repeat(100) + "file.png";
        var metadata = new NoteMetadata(null, List.of("", "Work//Java"), null, null, false, false, List.of(attachment));
        assertEquals(List.of("", "Work//Java"), metadata.tags());
        assertEquals(List.of(attachment), metadata.attachments());
        assertThrows(NullPointerException.class, () -> NoteMetadata.validTagDepth(null));
    }
}
