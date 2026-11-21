package dev.tuink.project.git;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class GitPathTest {
    @Test void byteIdentityDoesNotDependOnALossyOrEscapedLabel() {
        byte[] original = {(byte) 0xff, '\n', '\t', 27, '\\'};
        var path = new GitPath(original);
        original[0] = 'x';
        var copy = path.bytes(); copy[0] = 'y';
        assertEquals((byte) 0xff, path.bytes()[0]);
        assertTrue(path.utf8().isEmpty());
        assertEquals("�\\n\\t\\u001b\\\\", path.label());
        assertNotEquals(path, new GitPath(path.label().getBytes(StandardCharsets.UTF_8)));
        assertEquals(path, new GitPath(path.bytes()));
    }
    @Test void relativePathsRejectTraversalWithoutRewritingLegalFilenameBytes() {
        for (var name : new String[] {"", "/root", "../file", "a/../file", "a/./file", "a//file", "a\0b"})
            assertThrows(IllegalArgumentException.class, () -> new GitPath(name.getBytes(StandardCharsets.UTF_8)), name);
        for (var name : new String[] {"-flag", "space and\ttab", "embedded-repository/", "back\\slash", "名字.md"})
            assertEquals(name, new GitPath(name.getBytes(StandardCharsets.UTF_8)).utf8().orElseThrow());
    }
}
