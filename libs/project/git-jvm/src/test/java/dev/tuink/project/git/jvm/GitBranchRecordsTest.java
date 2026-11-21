package dev.tuink.project.git.jvm;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryBranches.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class GitBranchRecordsTest {
    private static final Request CONTEXT = new Request(new RepositorySnapshot.Location("file:///repo/", "file:///repo/.git/", "file:///repo/.git/"),
        new RepositorySnapshot.Head(RepositorySnapshot.HeadKind.BRANCH, "main", "a".repeat(40), "", 0, 0));
    private static final Ref TOPIC = new Ref("refs/heads/topic", "topic", "b".repeat(40), Scope.LOCAL, "topic", "", "", Tracking.NONE, 0, 0);
    private static final ComparisonRequest REQUEST = new ComparisonRequest(CONTEXT, TOPIC, Mode.TIPS);
    @Test void rawPathsStayBytesAndSha256ObjectIdsStayWhole() throws Exception {
        var header = (":100644 100755 " + "a".repeat(64) + " " + "b".repeat(64) + " R100\0").getBytes(StandardCharsets.US_ASCII);
        byte[] response = java.util.Arrays.copyOf(header, header.length + 7);
        System.arraycopy(new byte[]{'o', (byte)0xff, 0, 'n', '\n', (byte)0xfe, 0}, 0, response, header.length, 7);
        var change = GitBranchRecords.changes(REQUEST, "a".repeat(64), "b".repeat(64), response, 10).changes().getFirst();
        assertEquals(ChangeKind.RENAMED, change.kind()); assertEquals(64, change.afterObject().length());
        assertArrayEquals(new byte[]{'o', (byte)0xff}, change.beforePath().bytes());
        assertTrue(change.beforePath().utf8().isEmpty()); assertTrue(change.afterPath().label().contains("\\n"));
    }
    @Test void incompleteAndInconsistentTreeResponsesFailInsteadOfLosingFiles() {
        String valid = ":100644 100644 " + "a".repeat(40) + " " + "b".repeat(40) + " M\0path\0";
        for (String response : new String[]{valid.substring(0, valid.length() - 1), valid.replace(" M\0", " R100\0"),
            valid.replace(" M\0", " R101\0") + "target\0", valid.replace(" M\0", " D\0"),
            valid.replace(" M\0", " A\0"), valid.replace("100644", "000000"), valid.replace("path\0", "\0")})
            assertThrows(Exception.class, () -> GitBranchRecords.changes(REQUEST, CONTEXT.head().objectId(), TOPIC.objectId(), response.getBytes(StandardCharsets.UTF_8), 10));
    }
    @Test void catalogUsesNulFieldsAndRejectsBrokenFramingOrInvalidRefEncoding() throws Exception {
        String row = "refs/heads/topic\0" + TOPIC.objectId() + "\0commit\0\0refs/remotes/origin/topic\0[ahead 2, behind 3]\0" + "2026-11-16\0subject\0\n";
        var catalog = GitBranchRecords.catalog(CONTEXT, row.getBytes(StandardCharsets.UTF_8), 10);
        assertEquals(2, catalog.refs().getFirst().ahead()); assertEquals(3, catalog.refs().getFirst().behind());
        assertThrows(IOException.class, () -> GitBranchRecords.catalog(CONTEXT, row.stripTrailing().getBytes(StandardCharsets.UTF_8), 10));
        byte[] broken = row.getBytes(StandardCharsets.UTF_8); broken[11] = (byte)0xff;
        assertThrows(IOException.class, () -> GitBranchRecords.catalog(CONTEXT, broken, 10));
    }
}
