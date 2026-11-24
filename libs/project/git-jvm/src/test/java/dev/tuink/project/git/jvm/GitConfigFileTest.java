package dev.tuink.project.git.jvm;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.io.IOException;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitConfigFileTest {
    @TempDir Path root;

    @Test void remoteConfigCanBePublishedWithoutPosixAttributes() throws Exception {
        try (var filesystem = FileSystems.newFileSystem(root.resolve("config.zip"), Map.of("create", "true"))) {
            Path config = filesystem.getPath("/config"), lock = filesystem.getPath("/config.lock");
            assertFalse(Files.getFileStore(Files.writeString(config, "old")).supportsFileAttributeView("posix"));
            try (var transaction = new GitConfigFile(config)) {
                Files.writeString(transaction.candidate, "[remote \"origin\"]\n\turl = example\n");
                transaction.publish(() -> {});
            }
            assertEquals("[remote \"origin\"]\n\turl = example\n", Files.readString(config));
            assertFalse(Files.exists(lock));
        }
    }

    @Test void remoteConfigPublicationRetainsExistingPosixPermissions() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.getFileStore(root).supportsFileAttributeView("posix"));
        Path config = Files.writeString(root.resolve("config"), "old"), lock = root.resolve("config.lock");
        var permissions = PosixFilePermissions.fromString("rw-------");
        Files.setPosixFilePermissions(config, permissions);
        try (var transaction = new GitConfigFile(config)) {
            Files.writeString(transaction.candidate, "new");
            transaction.publish(() -> {});
        }
        assertEquals("new", Files.readString(config));
        assertEquals(permissions, Files.getPosixFilePermissions(config));
        assertFalse(Files.exists(lock));
    }

    @Test void relativeSymbolicAliasesUseThePhysicalTargetsNativeLock() throws Exception {
        Path folder = Files.createDirectory(root.resolve("shared"));
        Path target = Files.writeString(folder.resolve("settings"), "old");
        Path intermediate = Files.createSymbolicLink(root.resolve("alias"), Path.of("shared/settings"));
        Path alias = Files.createSymbolicLink(root.resolve("config"), intermediate.getFileName());
        Path lock = target.resolveSibling("settings.lock");
        try (var transaction = new GitConfigFile(alias)) {
            assertTrue(Files.exists(lock));
            assertFalse(Files.exists(alias.resolveSibling("config.lock")));
            Files.writeString(transaction.candidate, "new");
            transaction.publish(() -> {});
        }
        assertTrue(Files.isSymbolicLink(alias)); assertTrue(Files.isSymbolicLink(intermediate));
        assertEquals("new", Files.readString(target)); assertEquals("new", Files.readString(alias));
        assertFalse(Files.exists(lock));
    }

    @Test void aForeignTargetLockIsNeverRemovedEvenThroughAnAlias() throws Exception {
        Path target = Files.writeString(root.resolve("settings"), "old");
        Path alias = Files.createSymbolicLink(root.resolve("config"), target.getFileName());
        Path lock = Files.writeString(root.resolve("settings.lock"), "foreign");
        assertThrows(FileAlreadyExistsException.class, () -> new GitConfigFile(alias));
        assertEquals("foreign", Files.readString(lock));
        assertEquals("old", Files.readString(alias)); assertTrue(Files.isSymbolicLink(alias));
    }

    @Test void retargetingAnAliasToAnIdenticalFileCannotRedirectPublication() throws Exception {
        Path first = Files.writeString(root.resolve("first"), "old");
        Path second = Files.writeString(root.resolve("second"), "old");
        Path alias = Files.createSymbolicLink(root.resolve("config"), first.getFileName());
        try (var transaction = new GitConfigFile(alias)) {
            Files.writeString(transaction.candidate, "new");
            assertThrows(IOException.class, () -> transaction.publish(() -> {
                Files.delete(alias); Files.createSymbolicLink(alias, second.getFileName());
            }));
        }
        assertEquals(second, alias.toRealPath());
        assertEquals("old", Files.readString(first)); assertEquals("old", Files.readString(second));
        assertFalse(Files.exists(root.resolve("first.lock")));
    }

    @Test void lateFileReplacementAndContentEditsKeepTheExternalResult() throws Exception {
        for (boolean replacement : List.of(false, true)) {
            Path config = Files.writeString(root.resolve("config-" + replacement), "old");
            try (var transaction = new GitConfigFile(config)) {
                Files.writeString(transaction.candidate, "new");
                assertThrows(IOException.class, () -> transaction.publish(() -> {
                    if (replacement) {
                        Path other = Files.writeString(root.resolve("replacement"), "old");
                        Files.move(other, config, StandardCopyOption.REPLACE_EXISTING);
                    } else Files.writeString(config, "external");
                }));
            }
            assertEquals(replacement ? "old" : "external", Files.readString(config));
            assertFalse(Files.exists(config.resolveSibling(config.getFileName() + ".lock")));
        }
    }

    @Test void failedPreparationAndOversizedCandidatesDoNotPublish() throws Exception {
        Path config = Files.writeString(root.resolve("config"), "old");
        try (var transaction = new GitConfigFile(config)) { Files.writeString(transaction.candidate, "abandoned"); }
        assertEquals("old", Files.readString(config)); assertFalse(Files.exists(root.resolve("config.lock")));
        try (var transaction = new GitConfigFile(config)) {
            Files.writeString(transaction.candidate, "x".repeat(1024 * 1024 + 1));
            assertThrows(IOException.class, () -> transaction.publish(() -> {}));
        }
        assertEquals("old", Files.readString(config)); assertFalse(Files.exists(root.resolve("config.lock")));
    }

    @Test void newConfigurationStaysPrivateAndAConcurrentCreationIsKept() throws Exception {
        Path config = root.resolve("created");
        try (var transaction = new GitConfigFile(config)) {
            Files.writeString(transaction.candidate, "new"); transaction.publish(() -> {});
        }
        assertEquals("new", Files.readString(config));
        if (Files.getFileStore(root).supportsFileAttributeView("posix"))
            assertEquals(PosixFilePermissions.fromString("rw-------"), Files.getPosixFilePermissions(config));
        Path absent = root.resolve("appeared");
        try (var transaction = new GitConfigFile(absent)) {
            Files.writeString(transaction.candidate, "ours");
            assertThrows(IOException.class, () -> transaction.publish(() -> Files.writeString(absent, "external")));
        }
        assertEquals("external", Files.readString(absent));
    }

    @Test void replacingTheOwnedLockDoesNotPublishOrDeleteTheForeignLock() throws Exception {
        Path config = Files.writeString(root.resolve("config"), "old");
        Path lock = root.resolve("config.lock");
        try (var transaction = new GitConfigFile(config)) {
            Files.writeString(transaction.candidate, "ours");
            assertThrows(IOException.class, () -> transaction.publish(() -> {
                Path replacement = Files.writeString(root.resolve("foreign"), "foreign lock");
                Files.move(replacement, lock, StandardCopyOption.REPLACE_EXISTING);
            }));
        }
        assertEquals("old", Files.readString(config)); assertEquals("foreign lock", Files.readString(lock));
    }

    @Test void changedAccessPermissionsAreKeptAndCannotAuthorizeThePreparedWrite() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.getFileStore(root).supportsFileAttributeView("posix"));
        Path config = Files.writeString(root.resolve("config"), "old");
        Files.setPosixFilePermissions(config, PosixFilePermissions.fromString("rw-------"));
        var external = PosixFilePermissions.fromString("rw-r-----");
        try (var transaction = new GitConfigFile(config)) {
            Files.writeString(transaction.candidate, "ours");
            assertThrows(IOException.class, () -> transaction.publish(() -> Files.setPosixFilePermissions(config, external)));
        }
        assertEquals("old", Files.readString(config)); assertEquals(external, Files.getPosixFilePermissions(config));
    }

    @Test void aConfigurationWithALinuxAccessAclRetainsItsCompletePolicy() throws Exception {
        org.junit.jupiter.api.Assumptions.assumeTrue(System.getProperty("os.name").equals("Linux"));
        Path config = Files.writeString(root.resolve("config"), "old");
        var data = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN).putInt(2);
        for (int[] entry : new int[][]{{1,6,-1},{2,0,65534},{4,4,-1},{16,4,-1},{32,0,-1}})
            data.putShort((short) entry[0]).putShort((short) entry[1]).putInt(entry[2]);
        byte[] raw = config.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
        raw = java.util.Arrays.copyOf(raw, raw.length + 1);
        var provider = new dev.tuink.storage.jvm.LinuxXattrProvider();
        org.junit.jupiter.api.Assumptions.assumeTrue(provider.set(raw,
            "system.posix_acl_access\0".getBytes(java.nio.charset.StandardCharsets.US_ASCII), data.array()) == 0);
        var policy = dev.tuink.files.jvm.FileAccessAttributes.read(config);
        try (var transaction = new GitConfigFile(config)) {
            Files.writeString(transaction.candidate, "new"); transaction.publish(() -> {});
        }
        assertEquals("new", Files.readString(config));
        assertEquals(policy, dev.tuink.files.jvm.FileAccessAttributes.read(config));
    }
}
