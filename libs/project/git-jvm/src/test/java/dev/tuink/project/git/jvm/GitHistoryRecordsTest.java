package dev.tuink.project.git.jvm;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryHistory.*;
import java.nio.charset.StandardCharsets;
import java.io.IOException;
import java.util.List;
import org.junit.jupiter.api.Test;

class GitHistoryRecordsTest {
    private static final String OID = "a".repeat(40), VERSION = "b".repeat(64);
    private static final Target TARGET = new Target(new RepositoryBranches.Request(
        new RepositorySnapshot.Location("file:///repo/", "file:///repo/.git/", "file:///repo/.git/"),
        new RepositorySnapshot.Head(RepositorySnapshot.HeadKind.BRANCH, "main", OID, "", 0, 0)), null);
    private static byte[] row(String oid, String parents, String subject) { return (oid + "\0" + parents + "\0Автор\0date\0" + subject + "\0").getBytes(StandardCharsets.UTF_8); }
    @Test void nulFramingKeepsDisplayMetadataOutOfCommitIdentityAndRequiresACompletePage() throws Exception {
        var request = new PageRequest(TARGET, 0, 1, ""); byte[] bytes = row(OID, "", "subject\twith\ncontrols");
        var page = GitHistoryRecords.page(request, bytes, false, VERSION);
        assertEquals("Автор", page.commits().getFirst().author()); assertEquals("subject\twith\ncontrols", page.commits().getFirst().subject());
        assertThrows(IOException.class, () -> GitHistoryRecords.page(request, java.util.Arrays.copyOf(bytes, bytes.length - 1), false, VERSION));
        assertThrows(IOException.class, () -> GitHistoryRecords.page(request, row(OID, "", "x".repeat(16385)), false, VERSION));
        assertThrows(IllegalArgumentException.class, () -> GitHistoryRecords.page(request, row("--evil", "", "subject"), false, VERSION));
    }
    @Test void canonicalCommitHeadersDistinguishRootAndMergeParentsAndIgnoreMessageLines() throws Exception {
        String tree = "tree " + OID + "\n", parent = "b".repeat(40), other = "c".repeat(40);
        assertEquals(List.of(), GitHistoryRecords.parents((tree + "\nparent " + parent).getBytes(StandardCharsets.UTF_8)));
        assertEquals(List.of(parent, other), GitHistoryRecords.parents((tree + "parent " + parent + "\nparent " + other + "\n\nmessage").getBytes(StandardCharsets.UTF_8)));
        assertThrows(IOException.class, () -> GitHistoryRecords.parents((tree + "parent invalid\n\nmessage").getBytes(StandardCharsets.UTF_8)));
        assertThrows(IOException.class, () -> GitHistoryRecords.parents("message only".getBytes(StandardCharsets.UTF_8)));
    }
    @Test void pageBoundsRejectOverflowAndUnversionedContinuations() {
        assertThrows(IllegalArgumentException.class, () -> new PageRequest(TARGET, Integer.MAX_VALUE, 200, VERSION));
        assertThrows(IllegalArgumentException.class, () -> new PageRequest(TARGET, 1, 200, ""));
        assertThrows(IllegalArgumentException.class, () -> new PageRequest(TARGET, 4900, 200, VERSION));
        assertThrows(IllegalArgumentException.class, () -> new PageRequest(TARGET, 0, 201, ""));
    }
}
