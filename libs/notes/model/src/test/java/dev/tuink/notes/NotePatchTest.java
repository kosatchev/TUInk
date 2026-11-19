package dev.tuink.notes;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class NotePatchTest {
    @Test void editsUseOriginalOffsetsAndAreImmutable() {
        var edits = new ArrayList<>(List.of(new NotePatch.Edit(4, 6, "C"), new NotePatch.Edit(0, 2, "A")));
        NotePatch patch = new NotePatch(edits);
        edits.clear();
        assertEquals("A--C", patch.applyTo("aa--cc"));
        assertThrows(UnsupportedOperationException.class, () -> patch.edits().clear());
    }

    @Test void overlappingOrInvalidUtf16RangesCannotBePublished() {
        assertThrows(IllegalArgumentException.class, () -> new NotePatch(List.of(
            new NotePatch.Edit(0, 3, "a"), new NotePatch.Edit(2, 4, "b"))));
        assertThrows(IllegalArgumentException.class,
            () -> new NotePatch(List.of(new NotePatch.Edit(2, 2, "x"))).applyTo("a🙂b"));
        assertThrows(IllegalArgumentException.class,
            () -> new NotePatch(List.of(new NotePatch.Edit(0, 20, "x"))).applyTo("short"));
    }
}
