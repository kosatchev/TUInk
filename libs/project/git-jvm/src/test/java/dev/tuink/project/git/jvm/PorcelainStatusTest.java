package dev.tuink.project.git.jvm;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.RepositorySnapshot.*;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class PorcelainStatusTest {
    private static final Location LOCATION = new Location("file:///work/", "file:///work/.git/", "file:///work/.git/");
    private static final String HASH = "a".repeat(40);
    private static final String HEAD = "# branch.oid " + HASH + "\0# branch.head main\0";
    @Test void separatesIndexDiskRenameConflictSubmoduleAndRawPaths() {
        String records = HEAD + "# branch.upstream origin/main\0# branch.ab +3 -2\0# future.header ignored\0"
            + "1 MM N... 100644 100644 100644 " + HASH + " " + HASH + " both\tand\n.md\0"
            + "2 R. N... 100644 100644 100644 " + HASH + " " + HASH + " R100 new name\0old\nname\0"
            + "u UU N... 100644 100644 100644 100644 " + HASH + " " + HASH + " " + HASH + " conflict\0"
            + "1 .M SCMU 160000 160000 160000 " + HASH + " " + HASH + " submodule\0? -new\0";
        var result = PorcelainStatus.parse(LOCATION, records.getBytes(StandardCharsets.UTF_8), 20);
        assertEquals(3, result.head().ahead()); assertEquals(2, result.head().behind());
        assertEquals(HeadKind.BRANCH, result.head().kind()); assertEquals(5, result.entries().size());
        var both = result.entries().get(0);
        assertTrue(both.staged()); assertTrue(both.unstaged());
        assertEquals("both\tand\n.md", both.path().utf8().orElseThrow());
        assertEquals("old\nname", result.entries().get(1).originalPath().utf8().orElseThrow());
        assertTrue(result.entries().get(2).conflict());
        assertEquals(new Submodule(true, true, true, true), result.entries().get(3).submodule());
        assertTrue(result.entries().get(4).untracked());
    }
    @Test void incompleteOrUnsupportedResponsesCannotLookLikeACleanWorkingTree() {
        for (var text : new String[] {"", "# branch.head main\0", HEAD + "? unterminated",
            HEAD + "2 R. N... 100644 100644 100644 " + HASH + " " + HASH + " R100 renamed\0",
            HEAD + "1 Z. N... 100644 100644 100644 " + HASH + " " + HASH + " invalid\0"})
            assertThrows(IllegalArgumentException.class, () -> PorcelainStatus.parse(LOCATION, text.getBytes(StandardCharsets.UTF_8), 10));
        var limited = PorcelainStatus.parse(LOCATION, (HEAD + "? a\0? b\0").getBytes(StandardCharsets.UTF_8), 1);
        assertTrue(limited.truncated()); assertEquals(1, limited.entries().size());
    }
    @Test void unbornDetachedSha256AndUndecodableFilenamesRemainDistinct() {
        var unborn = PorcelainStatus.parse(LOCATION, "# branch.oid (initial)\0# branch.head main\0".getBytes(StandardCharsets.UTF_8), 10);
        assertEquals(HeadKind.UNBORN, unborn.head().kind()); assertTrue(unborn.head().objectId().isEmpty());
        var detached = PorcelainStatus.parse(LOCATION, ("# branch.oid " + "a".repeat(64) + "\0# branch.head (detached)\0").getBytes(StandardCharsets.UTF_8), 10);
        assertEquals(HeadKind.DETACHED, detached.head().kind());
        byte[] raw = (HEAD + "? x\0").getBytes(StandardCharsets.UTF_8); raw[raw.length - 2] = (byte) 0xff;
        assertArrayEquals(new byte[] {(byte) 0xff}, PorcelainStatus.parse(LOCATION, raw, 10).entries().get(0).path().bytes());
    }
}
