package dev.tuink.notes.jvm;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import dev.tuink.editor.storage.StorageOperation;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class VaultConfigurationTest {
    @TempDir Path root;

    @Test void createsExactCurrentConfigurationAndReplacesOnlyTheConfirmedVersion() throws Exception {
        var configuration = VaultConfiguration.defaults(root);
        var created = VaultConfiguration.create(configuration, StorageOperation.untracked());
        var loaded = VaultConfiguration.read(root);
        assertEquals(configuration, loaded.configuration());
        assertEquals(created.version(), loaded.version());
        assertTrue(Files.isDirectory(configuration.notesRoot()));
        assertTrue(Files.isDirectory(configuration.attachmentsRoot()));
        var replacement = new VaultConfiguration(root, ".", "media", false);
        var saved = VaultConfiguration.replace(created, replacement, StorageOperation.untracked());
        assertEquals(replacement, VaultConfiguration.read(root).configuration());
        assertEquals(saved.version(), VaultConfiguration.read(root).version());

        byte[] retained = Files.readAllBytes(configuration.configurationPath());
        assertThrows(IOException.class, () -> VaultConfiguration.replace(loaded, configuration, StorageOperation.untracked()));
        assertArrayEquals(retained, Files.readAllBytes(configuration.configurationPath()));
        assertThrows(IOException.class, () -> VaultConfiguration.create(configuration, StorageOperation.untracked()));
        assertArrayEquals(retained, Files.readAllBytes(configuration.configurationPath()));
    }

    @ParameterizedTest
    @ValueSource(strings = {
        "{\"format\":2,\"notesDirectory\":\"notes\",\"attachmentsDirectory\":\"attachments\",\"automatic\":true}",
        "{\"format\":1,\"notesDirectory\":\"notes\",\"attachmentsDirectory\":\"attachments\",\"automatic\":true,\"future\":0}",
        "{\"format\":1,\"format\":1,\"notesDirectory\":\"notes\",\"attachmentsDirectory\":\"attachments\",\"automatic\":true}",
        "{\"format\":1,\"notesDirectory\":\"notes\",\"attachmentsDirectory\":\"attachments\",\"automatic\":\"true\"}",
        "{format:1,notesDirectory:'notes',attachmentsDirectory:'attachments',automatic:true}",
        "{\"format\":1,\"notesDirectory\":\"notes\",\"attachmentsDirectory\":\"attachments\",\"automatic\":true,}",
        "{\"format\":01,\"notesDirectory\":\"notes\",\"attachmentsDirectory\":\"attachments\",\"automatic\":true}",
        "{\"format\":1,\"notesDirectory\":\"../outside\",\"attachmentsDirectory\":\"attachments\",\"automatic\":true}",
        "{\"format\":1,\"notesDirectory\":\"notes\",\"attachmentsDirectory\":\"attachments\"}"
    })
    void incompatibleOrCorruptConfigurationIsNeverRepairedOrOverwritten(String json) throws Exception {
        var original = VaultConfiguration.create(VaultConfiguration.defaults(root), StorageOperation.untracked());
        Path path = original.configuration().configurationPath();
        Files.writeString(path, json);
        byte[] retained = Files.readAllBytes(path);
        assertThrows(IOException.class, () -> VaultConfiguration.read(root));
        assertThrows(IOException.class, () -> VaultConfiguration.create(original.configuration(), StorageOperation.untracked()));
        assertThrows(IOException.class, () -> VaultConfiguration.replace(original, original.configuration(), StorageOperation.untracked()));
        assertArrayEquals(retained, Files.readAllBytes(path));
    }

    @Test void rejectsOversizeAndMalformedUtf8WithoutChangingTheBytes() throws Exception {
        Files.createDirectory(root.resolve(".tuink"));
        Path path = root.resolve(".tuink/vault.json");
        for (byte[] bytes : new byte[][] {new byte[] {(byte) 0xC3, 0x28}, " ".repeat(16 * 1024 + 1).getBytes(StandardCharsets.UTF_8)}) {
            Files.write(path, bytes);
            assertThrows(IOException.class, () -> VaultConfiguration.read(root));
            assertArrayEquals(bytes, Files.readAllBytes(path));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"../outside", "/outside", "notes/../outside", ".hidden", ".tuink", "notes//nested", "notes\\nested", "C:/outside"})
    void rejectsDirectoriesThatEscapeOrEnterHiddenServicePaths(String path) {
        assertThrows(IllegalArgumentException.class, () -> new VaultConfiguration(root, path, "attachments", true));
    }

    @Test void symlinkedConfigurationOrStorageDirectoriesCannotRedirectInitialization() throws Exception {
        assumeTrue(Files.getFileStore(root).supportsFileAttributeView("posix"));
        Path outside = Files.createDirectory(root.resolve("outside"));
        Files.writeString(outside.resolve("sentinel"), "retain");
        Files.createSymbolicLink(root.resolve("notes"), outside);
        assertThrows(IOException.class, () -> VaultConfiguration.create(VaultConfiguration.defaults(root), StorageOperation.untracked()));
        assertFalse(Files.exists(root.resolve(".tuink/vault.json")));
        assertEquals("retain", Files.readString(outside.resolve("sentinel")));
        Files.delete(root.resolve("notes"));
        Files.createSymbolicLink(root.resolve(".tuink"), outside);
        assertThrows(IOException.class, () -> VaultConfiguration.create(VaultConfiguration.defaults(root), StorageOperation.untracked()));
        assertFalse(Files.exists(outside.resolve("vault.json")));
    }

    @Test void cancellationBeforeInitializationDoesNotPublishConfigurationOrCreateStorage() throws Exception {
        var operation = StorageOperation.untracked(); operation.requestCancellation();
        assertThrows(InterruptedIOException.class, () -> VaultConfiguration.create(VaultConfiguration.defaults(root), operation));
        try (var entries = Files.list(root)) { assertEquals(0, entries.count()); }
    }

    @Test void anOrdinaryFolderWithoutTuinkDirectoryOrVaultFileRemainsAnAbsentConfiguration() throws Exception {
        assertThrows(NoSuchFileException.class, () -> VaultConfiguration.read(root));
        Files.createDirectory(root.resolve(".tuink"));
        assertThrows(NoSuchFileException.class, () -> VaultConfiguration.read(root));
        assertFalse(Files.exists(root.resolve(".tuink/vault.json")));
    }
}
